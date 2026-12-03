package uk.gov.justice.digital.hmpps.visitscheduler.service

import org.springframework.stereotype.Service
import uk.gov.justice.digital.hmpps.visitscheduler.dto.RecordVisitAttendanceDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.SnsDomainEventPublishDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.VisitDto

@Service
class VisitAttendanceService(
  private val visitAttendanceStoreService: VisitAttendanceStoreService,
  private val telemetryClientService: TelemetryClientService,
  private val snsService: SnsService,
) {
  fun recordAttendance(reference: String, attendance: RecordVisitAttendanceDto): VisitDto {
    val savedAttendance = visitAttendanceStoreService.recordAttendance(reference, attendance)

    telemetryClientService.trackVisitCompletedEvent(savedAttendance.visit, attendance, savedAttendance.isUpdate)
    snsService.sendVisitCompletedEvent(
      SnsDomainEventPublishDto(
        reference = savedAttendance.visit.reference,
        createdTimestamp = savedAttendance.visit.createdTimestamp,
        modifiedTimestamp = savedAttendance.eventAudit.createTimestamp,
        prisonerId = savedAttendance.visit.prisonerId,
        eventAuditId = savedAttendance.eventAudit.id,
        visitType = savedAttendance.visit.visitType,
      ),
      voRefund = attendance.voRefund == true,
      isUpdate = savedAttendance.isUpdate,
    )

    return savedAttendance.visit
  }
}
