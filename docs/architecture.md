# Architecture

## Overview

Simplio is a modular Kotlin Multiplatform application built around
independent automation features.

The macOS Desktop and iOS apps use Compose Multiplatform.

The architecture is intentionally developed incrementally from behavioral
requirements rather than fully designed upfront.

## Current Modules

```text
Simplio
│
├── desktopApp
│   └── Desktop application shell and feature composition
│
├── iosApp
│   └── Xcode application shell and Kotlin/Native composition
│
├── feature
│   └── attendance
│       └── Attendance behavior, persistence, and presentation
│
└── shared
    └── Cross-feature code when genuine reuse emerges
```

### desktopApp

Responsible for desktop-specific application concerns:

- application entry point;
- application lifecycle;
- window management;
- menu bar integration;
- macOS-specific integrations;
- feature composition and navigation;
- application-specific database location;
- initialization and lifecycle of feature dependencies.

Feature-specific business rules should not live here.

For Attendance, `desktopApp` owns the `DesktopAttendanceSession` composition root (Koin + account-scoped database), provides the macOS database path, initializes default package types and student groups before sync starts, and closes the feature database when the application exits.

### iosApp

Owns the iOS entry point, Xcode settings, Firebase client configuration, `IosAttendanceSession` composition root (Koin + account-scoped database + default catalog seeding), and Keychain session storage. The feature owns the lightweight mobile roster and its data flow. See [iOS attendance](architecture/ios-attendance.md) for the mobile workflow and how to run it.

### feature:attendance

Owns the attendance-management capability.

Its responsibilities include:

- student registration;
- package assignment;
- attendance recording;
- package usage tracking;
- attendance history;
- package renewal state;
- persistence of attendance data;
- attendance-related presentation behavior.

The feature keeps its business behavior independent from desktop platform APIs
where practical.

The feature uses Kotlin Multiplatform source sets to separate reusable behavior
from desktop-specific infrastructure:

```text
commonMain
├── domain models, schedules, and rules
├── repository contracts and use cases
├── Room schema (v17), DAOs, entities, and migrations
├── Room repository implementations and transaction runner
├── Firestore sync coordinator, outbox, pull, and conflict resolution
├── Koin feature module (`attendanceModule`)
├── default catalog seeders
└── shared presentation state, ViewModel, and Compose UI

desktopMain
└── file-backed AttendanceDatabase creation and desktop schedule helpers

iosMain
└── lightweight iOS attendance UI (`IosAttendanceHome`, `AttendanceRosterScreen`, `IosStudentDetailsScreen`) and file-backed AttendanceDatabase creation
```

`commonTest` contains platform-independent behavior and persistence integration
tests.

`desktopTest` contains tests that require desktop/JVM infrastructure, such as
opening and reopening a file-backed database.

### shared

Contains code genuinely shared by multiple features.

Code should not be moved into `shared` in anticipation of possible future reuse.

## Persistence and Composition

Attendance persistence uses Room with SQLite.

The Attendance feature defines how its database is structured and how an
Attendance database is opened from a supplied file path (`createAttendanceDatabase`).

The application shells (`desktopApp` and `iosApp`) decide where the database is stored per account (see [Account-scoped local storage](architecture/account-local-storage.md) and [iOS attendance](architecture/ios-attendance.md)) and wire Koin via `DesktopAttendanceSession` / `IosAttendanceSession`:

```text
desktopApp / iosApp (DesktopAttendanceSession / IosAttendanceSession)
    ↓
Koin (attendanceModule + platform module)
    ↓
use cases / repositories / transaction runner
    ↓
AttendanceDatabase
```

The presentation layer should depend on feature-facing APIs rather than
accessing DAOs or the database directly.

## Dependency Direction

The current module dependency direction is:

```text
desktopApp / iosApp
    ↓
feature:attendance
    ↓
shared
```

Feature business behavior must not depend on `desktopApp`.

The desktop application may depend on feature implementation details required
for application composition, but business rules remain owned by the feature.

Platform-specific concerns such as the macOS application data directory belong
to `desktopApp`.

Feature-specific infrastructure that does not depend on the application shell
belongs to the feature module.

Code should only move into `shared` when genuine reuse across features appears.

## Architecture Decisions

Significant architectural decisions are documented separately as Architecture
Decision Records:

- [ADR-001: Organize Simplio Around Feature Modules](adr/001-feature-module-architecture.md)
- [ADR-002: Compose Desktop Persistence at the Application Boundary](adr/002-desktop-persistence-composition.md) (boundary preserved; manual `AttendanceComponent` superseded by Koin and account-scoped sessions)
