package uk.gov.justice.digital.hmpps.visitscheduler.dto

import uk.gov.justice.digital.hmpps.visitscheduler.dto.audit.EventAuditDto

data class RecordedVisitAttendanceDto(
  val visit: VisitDto,
  val eventAudit: EventAuditDto,
  val isUpdate: Boolean,
)
