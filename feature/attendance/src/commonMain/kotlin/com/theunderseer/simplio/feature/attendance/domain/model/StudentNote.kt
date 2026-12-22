package com.theunderseer.simplio.feature.attendance.domain.model

const val MAX_STUDENT_NOTE_LENGTH = 4_000

fun isValidStudentNote(note: String): Boolean = note.length <= MAX_STUDENT_NOTE_LENGTH

class InvalidStudentNote : IllegalArgumentException("Student note cannot exceed $MAX_STUDENT_NOTE_LENGTH characters")
