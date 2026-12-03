package uk.gov.justice.digital.hmpps.visitscheduler.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import uk.gov.justice.digital.hmpps.visitscheduler.dto.MigrateVisitAttendanceRequestDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.RecordVisitAttendanceDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.VisitDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.VisitorAttendanceDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.builder.VisitDtoBuilder
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.ApplicationMethodType
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.EventAuditType
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.UserType
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitStatus
import uk.gov.justice.digital.hmpps.visitscheduler.exception.VisitNotFoundException
import uk.gov.justice.digital.hmpps.visitscheduler.model.entity.VisitAttendanceDetails
import uk.gov.justice.digital.hmpps.visitscheduler.repository.VisitRepository

@Service
class MigrateVisitAttendanceStoreService(
  private val visitRepository: VisitRepository,
  private val attendanceStore: VisitAttendanceStoreService,
  private val visitDtoBuilder: VisitDtoBuilder,
  private val auditService: VisitEventAuditService,
) {
  @Transactional
  fun migrate(reference: String, request: MigrateVisitAttendanceRequestDto): VisitDto {
    val visit = visitRepository.findByReferenceForUpdate(reference)
      ?: throw VisitNotFoundException("Visit reference $reference not found")

    val details = request.attendanceDetails
    attendanceStore.validate(
      visit,
      RecordVisitAttendanceDto(
        visitSubStatus = request.visitSubStatus,
        outcomeStatus = request.outcomeStatus,
        actionedBy = "SYSTEM",
        visitors = request.visitors.map { VisitorAttendanceDto(it.nomisPersonId, it.attended) },
        search = details?.search,
      ),
    )

    visit.visitStatus = VisitStatus.COMPLETED
    visit.visitSubStatus = request.visitSubStatus
    visit.outcomeStatus = request.outcomeStatus

    val visitorsById = request.visitors.associateBy { it.nomisPersonId }
    visit.visitors.forEach { visitor ->
      visitor.attended = visitorsById[visitor.nomisPersonId]?.attended
    }

    val search = details?.search
    if (search != null || visit.attendanceDetails != null) {
      val savedDetails = visit.attendanceDetails ?: VisitAttendanceDetails(visitId = visit.id, visit = visit)
      savedDetails.searchSubject = search?.subject
      savedDetails.searchType = search?.type
      visit.attendanceDetails = savedDetails
    }
    visit.attendanceDetails?.let {
      if (it.searchSubject == null && it.searchType == null && it.actualStartTime == null && it.actualEndTime == null && it.voRefund == null) {
        visit.attendanceDetails = null
      }
    }

    val updated = visitDtoBuilder.build(visitRepository.saveAndFlush(visit))

    auditService.saveBookingEventAudit(
      actionedByValue = null,
      visit = updated,
      type = EventAuditType.MIGRATED_VISIT_ATTENDANCE,
      applicationMethodType = ApplicationMethodType.NOT_APPLICABLE,
      userType = UserType.SYSTEM,
    )

    return updated
  }
}
