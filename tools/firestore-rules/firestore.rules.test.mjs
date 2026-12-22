import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { after, before, beforeEach, test } from 'node:test';
import { assertFails, assertSucceeds, initializeTestEnvironment } from '@firebase/rules-unit-testing';
import { collection, collectionGroup, deleteDoc, doc, getDoc, getDocs, setDoc, updateDoc, writeBatch } from 'firebase/firestore';

const projectId = 'demo-simplio-rules';
const currentProtocolVersion = 8;
const attendanceCollections = [
  'studentGroups', 'packageTypes', 'students', 'studentPackages',
  'attendance', 'classSchedules', 'classSessions',
];
let environment;

const recordData = (overrides = {}) => ({
  schemaVersion: 1,
  isDeleted: false,
  lastMutationId: 'mutation-1',
  ...overrides,
});

const headData = (batchId, protocolVersion = currentProtocolVersion) => ({
  batchId,
  protocolVersion,
});

const receiptData = (batchId, protocolVersion = currentProtocolVersion, mutationIds = ['mutation-1']) => ({
  batchId,
  protocolVersion,
  mutationIds,
});

async function commitBatch(db, uid, batchId, protocolVersion = currentProtocolVersion) {
  const upload = writeBatch(db);
  upload.set(doc(db, 'users', uid, 'students', `student-${batchId}`), recordData({ lastMutationId: `mut-${batchId}` }));
  upload.set(doc(db, 'users', uid, 'syncState', 'attendance'), headData(batchId, protocolVersion));
  upload.set(doc(db, 'users', uid, 'syncReceipts', batchId), receiptData(batchId, protocolVersion, [`mut-${batchId}`]));
  return upload.commit();
}

before(async () => {
  assert.equal(process.env.FIRESTORE_EMULATOR_HOST, '127.0.0.1:8189');
  environment = await initializeTestEnvironment({
    projectId,
    firestore: {
      host: '127.0.0.1',
      port: 8189,
      rules: await readFile(new URL('../../firestore.rules', import.meta.url), 'utf8'),
    },
  });
});

beforeEach(async () => environment.clearFirestore());
after(async () => environment?.cleanup());

test('each teacher can create, list, and update valid records in their own workspace', async () => {
  for (const uid of ['teacher-a', 'teacher-b']) {
    const db = environment.authenticatedContext(uid, { email_verified: true }).firestore();
    for (const collectionId of attendanceCollections) {
      const records = collection(db, 'users', uid, collectionId);
      assert.equal((await assertSucceeds(getDocs(records))).size, 0);
      const record = doc(records, 'record-1');
      await assertSucceeds(setDoc(record, recordData()));
      await assertSucceeds(updateDoc(record, recordData({ isDeleted: true, lastMutationId: 'mutation-2' })));
      assert.equal((await assertSucceeds(getDoc(record))).data().isDeleted, true);
      assert.equal((await assertSucceeds(getDocs(records))).size, 1);
      await assertFails(deleteDoc(record));
    }
  }
});

test('another teacher and a signed-out client cannot read, query, create, or change records', async () => {
  const owner = environment.authenticatedContext('teacher-a', { email_verified: true }).firestore();
  const other = environment.authenticatedContext('teacher-b', { email_verified: true }).firestore();
  const signedOut = environment.unauthenticatedContext().firestore();
  for (const collectionId of attendanceCollections) {
    const path = `users/teacher-a/${collectionId}`;
    await assertSucceeds(setDoc(doc(owner, path, 'record-1'), recordData()));
    for (const db of [other, signedOut]) {
      await assertFails(getDoc(doc(db, path, 'record-1')));
      await assertFails(getDocs(collection(db, path)));
      await assertFails(setDoc(doc(db, path, 'record-2'), recordData()));
      await assertFails(updateDoc(doc(db, path, 'record-1'), recordData({ isDeleted: true })));
      await assertFails(deleteDoc(doc(db, path, 'record-1')));
    }
  }
  await assertFails(getDocs(collectionGroup(other, 'students')));
});

test('a teacher can atomically commit a record, sync head, and immutable receipt', async () => {
  const db = environment.authenticatedContext('teacher-a', { email_verified: true }).firestore();
  const head = doc(db, 'users/teacher-a/syncState/attendance');
  const receipt = doc(db, 'users/teacher-a/syncReceipts/batch-1');
  await assertSucceeds(commitBatch(db, 'teacher-a', 'batch-1'));
  assert.equal((await assertSucceeds(getDoc(receipt))).data().batchId, 'batch-1');
  assert.equal((await assertSucceeds(getDoc(head))).data().batchId, 'batch-1');

  const second = writeBatch(db);
  second.set(head, headData('batch-2'));
  second.set(doc(db, 'users/teacher-a/syncReceipts/batch-2'), receiptData('batch-2'));
  await assertSucceeds(second.commit());

  await assertFails(deleteDoc(head));
  await assertFails(updateDoc(receipt, receiptData('batch-1', currentProtocolVersion, ['changed'])));
  await assertFails(deleteDoc(receipt));
});

test('listing syncState or syncReceipts collections is denied even for the workspace owner', async () => {
  const owner = environment.authenticatedContext('teacher-a', { email_verified: true }).firestore();
  await assertSucceeds(commitBatch(owner, 'teacher-a', 'batch-1'));
  await assertFails(getDocs(collection(owner, 'users/teacher-a/syncState')));
  await assertFails(getDocs(collection(owner, 'users/teacher-a/syncReceipts')));
});

test('a write to another workspace rejects the entire batch and protects sync metadata', async () => {
  const owner = environment.authenticatedContext('teacher-a', { email_verified: true }).firestore();
  const other = environment.authenticatedContext('teacher-b', { email_verified: true }).firestore();
  const signedOut = environment.unauthenticatedContext().firestore();
  await assertSucceeds(commitBatch(owner, 'teacher-a', 'batch-1'));
  for (const path of ['syncState/attendance', 'syncReceipts/batch-1']) {
    const absolutePath = `users/teacher-a/${path}`;
    for (const db of [other, signedOut]) {
      await assertFails(getDoc(doc(db, absolutePath)));
      await assertFails(updateDoc(doc(db, absolutePath), headData('changed')));
    }
  }
  await assertFails(setDoc(doc(other, 'users/teacher-a/syncReceipts/batch-2'), receiptData('batch-2')));

  const ownStudent = doc(other, 'users/teacher-b/students/student-1');
  const batch = writeBatch(other);
  batch.set(ownStudent, recordData());
  batch.update(doc(other, 'users/teacher-a/syncState/attendance'), headData('changed'));
  await assertFails(batch.commit());
  assert.equal((await assertSucceeds(getDoc(ownStudent))).exists(), false);
});

test('malformed record envelopes, receipts, and uncoupled sync head updates are rejected', async () => {
  const owner = environment.authenticatedContext('teacher-a', { email_verified: true }).firestore();
  const student = doc(owner, 'users/teacher-a/students/student-1');
  await assertFails(setDoc(student, { isDeleted: false }));
  await assertFails(setDoc(student, recordData({ schemaVersion: 0 })));
  await assertFails(setDoc(student, recordData({ schemaVersion: '1' })));
  await assertFails(setDoc(student, recordData({ isDeleted: 'false' })));
  await assertFails(setDoc(student, recordData({ lastMutationId: '' })));

  // Receipt validation
  await assertFails(setDoc(doc(owner, 'users/teacher-a/syncReceipts/batch-x'), receiptData('wrong-id')));
  await assertFails(setDoc(doc(owner, 'users/teacher-a/syncReceipts/batch-x'), receiptData('batch-x', 0)));
  await assertFails(setDoc(doc(owner, 'users/teacher-a/syncReceipts/batch-x'), receiptData('batch-x', currentProtocolVersion, [])));

  // Sync head cannot advance without a matching receipt created in the same commit
  await assertFails(setDoc(doc(owner, 'users/teacher-a/syncState/attendance'), headData('missing-receipt')));

  // Protocol version cannot downgrade
  await assertSucceeds(commitBatch(owner, 'teacher-a', 'batch-1', currentProtocolVersion));
  const downgrade = writeBatch(owner);
  downgrade.set(doc(owner, 'users/teacher-a/syncState/attendance'), headData('batch-old', currentProtocolVersion - 1));
  downgrade.set(doc(owner, 'users/teacher-a/syncReceipts/batch-old'), receiptData('batch-old', currentProtocolVersion - 1));
  await assertFails(downgrade.commit());
});

test('access to unspecified paths is denied even inside the caller’s workspace', async () => {
  const db = environment.authenticatedContext('teacher-a', { email_verified: true }).firestore();
  await assertFails(setDoc(doc(db, 'users/teacher-a'), { admin: true }));
  await assertFails(setDoc(doc(db, 'users/teacher-a/other/record-1'), { value: true }));
  await assertFails(setDoc(doc(db, 'users/teacher-a/syncState/other'), { value: true }));
});

test('an unverified or missing-claim account cannot read or write its own workspace', async () => {
  const path = 'users/teacher-new/students';
  const missingClaim = environment.authenticatedContext('teacher-new', {}).firestore();
  const pending = environment.authenticatedContext('teacher-new', { email_verified: false }).firestore();
  const verified = environment.authenticatedContext('teacher-new', { email_verified: true }).firestore();

  for (const db of [missingClaim, pending]) {
    await assertFails(getDocs(collection(db, path)));
    await assertFails(setDoc(doc(db, path, 'student-1'), recordData()));
    await assertFails(getDoc(doc(db, 'users/teacher-new/syncState/attendance')));
    await assertFails(setDoc(doc(db, 'users/teacher-new/syncReceipts/batch-1'), receiptData('batch-1')));
  }

  await assertSucceeds(setDoc(doc(verified, path, 'student-1'), recordData()));
  assert.equal((await assertSucceeds(getDocs(collection(verified, path)))).size, 1);
});
