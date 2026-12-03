package uk.gov.justice.digital.hmpps.visitscheduler.service

import jakarta.validation.ValidationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import uk.gov.justice.digital.hmpps.visitscheduler.dto.RecordVisitAttendanceDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.RecordedVisitAttendanceDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.builder.VisitDtoBuilder
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.ApplicationMethodType
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.EventAuditType
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.OutcomeStatus
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.UserType
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitStatus
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitSubStatus
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitType
import uk.gov.justice.digital.hmpps.visitscheduler.exception.VisitNotFoundException
import uk.gov.justice.digital.hmpps.visitscheduler.model.entity.Visit
import uk.gov.justice.digital.hmpps.visitscheduler.model.entity.VisitAttendanceDetails
import uk.gov.justice.digital.hmpps.visitscheduler.repository.VisitRepository
import java.time.LocalDateTime

@Service
@Transactional
class VisitAttendanceStoreService(
  private val visitRepository: VisitRepository,
  private val visitDtoBuilder: VisitDtoBuilder,
  private val visitEventAuditService: VisitEventAuditService,
) {
  fun recordAttendance(reference: String, attendance: RecordVisitAttendanceDto): RecordedVisitAttendanceDto {
    val visit = visitRepository.findByReferenceForUpdate(reference)
      ?: throw VisitNotFoundException("Visit reference $reference not found")

    validate(visit, attendance)

    val isUpdate = visit.visitStatus == VisitStatus.COMPLETED
    visit.visitStatus = VisitStatus.COMPLETED
    visit.visitSubStatus = attendance.visitSubStatus
    visit.outcomeStatus = attendance.outcomeStatus

    val visitorsById = attendance.visitors.orEmpty().associateBy { it.nomisPersonId }
    visit.visitors.forEach { it.attended = visitorsById[it.nomisPersonId]?.attended }

    updateAttendanceDetails(visit, attendance)

    val updatedVisit = visitDtoBuilder.build(visitRepository.saveAndFlush(visit))
    val eventAudit = visitEventAuditService.saveBookingEventAudit(
      actionedByValue = attendance.actionedBy,
      visit = updatedVisit,
      type = EventAuditType.COMPLETED_VISIT,
      applicationMethodType = ApplicationMethodType.NOT_APPLICABLE,
      userType = UserType.STAFF,
      text = "Visit attendance recorded: ${attendance.visitSubStatus} (${attendance.outcomeStatus})",
    )

    return RecordedVisitAttendanceDto(updatedVisit, eventAudit, isUpdate)
  }

  private fun updateAttendanceDetails(visit: Visit, attendance: RecordVisitAttendanceDto) {
    if (attendance.search == null &&
      attendance.actualStartTime == null &&
      attendance.actualEndTime == null &&
      attendance.voRefund == null
    ) {
      // It's possible for a visit attendance to remove all optional fields.
      visit.attendanceDetails = null
      return
    }

    val details = visit.attendanceDetails ?: VisitAttendanceDetails(visitId = visit.id, visit = visit)
    details.searchSubject = attendance.search?.subject
    details.searchType = attendance.search?.type
    details.actualStartTime = attendance.actualStartTime
    details.actualEndTime = attendance.actualEndTime
    details.voRefund = attendance.voRefund
    visit.attendanceDetails = details
  }

  internal fun validate(visit: Visit, attendance: RecordVisitAttendanceDto) {
    if (visit.visitType != VisitType.SOCIAL) throw ValidationException("Only SOCIAL visits can be completed")

    val approvedBooking = visit.visitStatus == VisitStatus.BOOKED &&
      visit.visitSubStatus in setOf(VisitSubStatus.APPROVED, VisitSubStatus.AUTO_APPROVED)

    if (!approvedBooking && visit.visitStatus != VisitStatus.COMPLETED) {
      throw ValidationException("Visit ${visit.reference} is not eligible for attendance recording")
    }
    if (approvedBooking && visit.sessionSlot.slotStart.isAfter(LocalDateTime.now())) {
      throw ValidationException("Attendance cannot be recorded for visit ${visit.reference} before its scheduled start time")
    }

    val allowedOutcomes = when (attendance.visitSubStatus) {
      VisitSubStatus.CONDUCTED -> setOf(
        OutcomeStatus.COMPLETED_NORMALLY,
        OutcomeStatus.PRISONER_COMPLETED_EARLY,
        OutcomeStatus.TERMINATED_BY_STAFF,
        OutcomeStatus.VISITOR_COMPLETED_EARLY,
      )
      VisitSubStatus.NOT_CONDUCTED -> setOf(
        OutcomeStatus.PRISONER_REFUSED_TO_ATTEND,
        OutcomeStatus.VISITOR_DECLINED_ENTRY,
        OutcomeStatus.VISITOR_DID_NOT_ARRIVE,
        OutcomeStatus.VISITOR_FAILED_SECURITY_CHECKS,
        OutcomeStatus.NOT_RECORDED,
      )
      else -> throw ValidationException("Visit substatus must be CONDUCTED or NOT_CONDUCTED")
    }
    if (attendance.outcomeStatus !in allowedOutcomes) {
      throw ValidationException("Outcome ${attendance.outcomeStatus} is not valid for ${attendance.visitSubStatus}")
    }

    val search = attendance.search
    if (search != null && search.type == null) {
      throw ValidationException("Search type is required when search details are provided")
    }

    val visitorIds = attendance.visitors.orEmpty().map { it.nomisPersonId }
    if (visitorIds.distinct().size != visitorIds.size) {
      throw ValidationException("Visitor attendance must not contain duplicate visitor IDs")
    }

    val bookedVisitorIds = visit.visitors.map { it.nomisPersonId }.toSet()
    if (visitorIds.any { it !in bookedVisitorIds }) {
      throw ValidationException("Attendance can only be recorded for visitors on the visit")
    }

    if (attendance.visitSubStatus == VisitSubStatus.CONDUCTED && attendance.voRefund != null) {
      throw ValidationException("Visiting-order refunds can only be requested for NOT_CONDUCTED visits")
    }

    if (attendance.visitSubStatus == VisitSubStatus.NOT_CONDUCTED &&
      (attendance.actualStartTime != null || attendance.actualEndTime != null)
    ) {
      throw ValidationException("Actual visit times can only be recorded for CONDUCTED visits")
    }

    if (attendance.actualStartTime != null &&
      attendance.actualEndTime != null &&
      attendance.actualEndTime < attendance.actualStartTime
    ) {
      throw ValidationException("Actual end time must be on or after actual start time")
    }
  }
}
