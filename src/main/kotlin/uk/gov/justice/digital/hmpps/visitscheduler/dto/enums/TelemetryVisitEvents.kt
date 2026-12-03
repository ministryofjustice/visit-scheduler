package uk.gov.justice.digital.hmpps.visitscheduler.dto.enums

enum class TelemetryVisitEvents(val eventName: String) {
  VISIT_SLOT_RESERVED_EVENT("visit-slot-reserved"),
  VISIT_CHANGED_EVENT("visit-changed"),
  VISIT_BOOKED_EVENT("visit-booked"),
  VISIT_COMPLETED_EVENT("visit-completed"),
  VISIT_REQUESTED_EVENT("visit-requested"),
  VISIT_REQUEST_APPROVED_EVENT("visit-request-approved"),
  VISIT_REQUEST_REJECTED_EVENT("visit-request-rejected"),
  VISIT_REQUEST_AUTO_REJECTED_EVENT("visit-request-auto-rejected"),
  APPLICATION_SLOT_CHANGED_EVENT("application-slot-changed"),
  VISIT_CANCELLED_EVENT("visit-cancelled"),
  APPLICATION_DELETED_EVENT("visit-slot-released"),
  VISIT_MIGRATED_EVENT("visit-migrated"),
  VISIT_ATTENDANCE_MIGRATED_EVENT("visit-attendance-migrated"),
  CANCELLED_VISIT_MIGRATED_EVENT("cancelled-visit-migrated"),
  ACCESS_DENIED_ERROR_EVENT("visit-access-denied-error"),
  INTERNAL_SERVER_ERROR_EVENT("visit-internal-server-error"),
  BAD_REQUEST_ERROR_EVENT("visit-bad-request-error"),
  PUBLISH_ERROR_EVENT("visit-publish-event-error"),
  FLAGGED_VISIT_EVENT("flagged-visit-event"),
  UNFLAGGED_VISIT_EVENT("unflagged-visit-event"),

  // exclude dates
  ADD_PRISON_EXCLUDE_DATE_EVENT("add-exclude-date"),
  REMOVE_PRISON_EXCLUDE_DATE_EVENT("remove-exclude-date"),
  ADD_SESSION_EXCLUDE_DATE_EVENT("add-session-exclude-date"),
  REMOVE_SESSION_EXCLUDE_DATE_EVENT("remove-session-exclude-date"),

  // Prison Config Changes
  PRISON_CONFIG_UPDATED_EVENT("prison-config-updated"),

  // reporting
  VISIT_COUNTS_REPORT("visit-counts-report"),
  OVERBOOKED_SESSION_REPORT("overbooked-sessions-report"),

  // Prisoner merges
  MANUAL_MERGE_EVENT_FAILED_FOR_PRISONER("manual-prisoner-merge-event-failed"),

  // Non-association sessions
  NON_ASSOCIATION_SESSION("non-association-sessions"),
}
