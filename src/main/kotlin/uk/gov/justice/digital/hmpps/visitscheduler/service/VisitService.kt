package uk.gov.justice.digital.hmpps.visitscheduler.service

import jakarta.validation.ValidationException
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Lazy
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import org.springframework.data.web.PagedModel
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import uk.gov.justice.digital.hmpps.visitscheduler.dto.BookingRequestDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.CancelVisitDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.CancelVisitFromExternalSystemDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.CreateVisitFromExternalSystemDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.SnsDomainEventPublishDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.UpdateVisitFromExternalSystemDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.VisitDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.VisitPreviewDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.audit.EventAuditDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.builder.VisitDtoBuilder
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.ApplicationMethodType
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.EventAuditType
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.UnFlagEventReason
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.UserType
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitRestriction
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitRestriction.CLOSED
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitRestriction.OPEN
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitRestriction.UNKNOWN
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitStatus
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitSubStatus
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitType
import uk.gov.justice.digital.hmpps.visitscheduler.dto.visit.VisitorLastApprovedDateDto
import uk.gov.justice.digital.hmpps.visitscheduler.exception.VisitNotFoundException
import uk.gov.justice.digital.hmpps.visitscheduler.model.VisitFilter
import uk.gov.justice.digital.hmpps.visitscheduler.model.entity.Visit
import uk.gov.justice.digital.hmpps.visitscheduler.repository.VisitRepository
import uk.gov.justice.digital.hmpps.visitscheduler.utils.diff.UpdateVisitSummaryUtil
import java.time.LocalDate
import java.time.LocalDateTime

@Service
class VisitService(
  private val visitRepository: VisitRepository,
  private val visitStoreService: VisitStoreService,
  private val telemetryClientService: TelemetryClientService,
  private val eventAuditService: VisitEventAuditService,
  private val snsService: SnsService,
  private val updateVisitSummaryUtil: UpdateVisitSummaryUtil,
  private val visitNotificationTransactionalService: VisitNotificationTransactionalService,
) {
  @Lazy
  @Autowired
  private lateinit var visitEventAuditService: VisitEventAuditService

  @Autowired
  private lateinit var visitDtoBuilder: VisitDtoBuilder

  companion object {
    val LOG: Logger = LoggerFactory.getLogger(this::class.java)
    const val MAX_RECORDS = 10000
  }

  fun bookVisit(applicationReference: String, bookingRequestDto: BookingRequestDto): VisitDto {
    val alreadyBookedVisit = visitStoreService.checkApplicationAlreadyComplete(applicationReference)
    alreadyBookedVisit?.let {
      return alreadyBookedVisit
    }

    val booking = visitStoreService.createOrUpdateBooking(applicationReference, bookingRequestDto)
    return processBookingEvents(booking, bookingRequestDto)
  }

  fun createVisitFromExternalSystem(createVisitFromExternalSystemDto: CreateVisitFromExternalSystemDto): VisitDto {
    val userType = createVisitFromExternalSystemDto.userType ?: UserType.PRISONER
    validateExternalVisitActionedBy(createVisitFromExternalSystemDto.actionedBy, userType)
    val actionedBy = resolveExternalVisitActionedBy(
      createVisitFromExternalSystemDto.actionedBy,
      userType,
      createVisitFromExternalSystemDto.prisonerId,
    )
    val booking = visitStoreService.createVisitFromExternalSystem(createVisitFromExternalSystemDto)

    return processCreateVisitFromExternalSystemEvents(booking, createVisitFromExternalSystemDto, actionedBy, userType)
  }

  fun updateBookedVisit(applicationReference: String, bookingRequestDto: BookingRequestDto): VisitDto {
    visitStoreService.checkApplicationAlreadyComplete(applicationReference)?.let {
      return it
    }

    val existingVisit = visitStoreService.getBookingByApplicationReference(applicationReference)
    val updatedVisit = visitStoreService.createOrUpdateBooking(applicationReference, bookingRequestDto)

    processUpdateBookingEvents(
      visitBeforeUpdate = existingVisit,
      visitAfterUpdate = updatedVisit,
      bookingRequestDto = bookingRequestDto,
    )

    return updatedVisit
  }

  @Transactional
  fun getBookedVisitByApplicationReference(applicationReference: String): VisitDto {
    val visit = visitRepository.findVisitByApplicationReference(applicationReference)

    if (visit == null) {
      throw VisitNotFoundException("Visit not found for application reference")
    }

    return visitDtoBuilder.build(visit)
  }

  @Transactional
  fun getBookCountForSlot(sessionSlotId: Long, restriction: VisitRestriction): Long = when (restriction) {
    OPEN -> visitRepository.getCountOfBookedForOpenSessionSlot(sessionSlotId)
    CLOSED -> visitRepository.getCountOfBookedForClosedSessionSlot(sessionSlotId)
    UNKNOWN -> throw IllegalStateException("Cant acquire a book count for an UNKNOWN restriction")
  }

  fun cancelVisit(reference: String, cancelVisitDto: CancelVisitDto): VisitDto {
    val alreadyCancelledVisit = visitStoreService.checkBookingAlreadyCancelled(reference)
    alreadyCancelledVisit?.let {
      return alreadyCancelledVisit
    }

    val cancelledVisit = visitStoreService.cancelVisit(reference, cancelVisitDto.cancelOutcome, cancelVisitDto.userType)
    return processCancelEvents(cancelledVisit, cancelVisitDto.actionedBy, cancelVisitDto.userType, cancelVisitDto.applicationMethodType)
  }

  fun cancelVisitFromExternalSystem(reference: String, request: CancelVisitFromExternalSystemDto): VisitDto {
    validateExternalVisitActionedBy(request.actionedBy, request.userType)
    val result = visitStoreService.cancelVisitFromExternalSystem(reference, request)
    return if (result.alreadyCancelled) result.visit else processCancelEvents(result.visit, result.actionedBy, request.userType, request.applicationMethodType)
  }

  @Transactional(readOnly = true)
  fun findVisitsByFilterPageableDescending(visitFilter: VisitFilter, pageablePage: Int? = null, pageableSize: Int? = null): Page<VisitDto> {
    if (visitFilter.prisonCode == null && visitFilter.prisonerId == null) {
      throw ValidationException("Must have prisonId or prisonerId")
    }

    val page: Pageable = PageRequest.of(pageablePage ?: 0, pageableSize ?: MAX_RECORDS)
    return findVisitsOrderByDateAndTime(visitFilter, pageable = page).map { visitDtoBuilder.build(it) }
  }

  @Transactional(readOnly = true)
  fun findVisitReferences(
    fromDate: LocalDate,
    toDate: LocalDate,
    prisonerId: String?,
    prisonCode: String?,
    visitStatus: VisitStatus?,
    visitType: VisitType?,
    page: Int,
    size: Int,
  ): PagedModel<String> {
    if (toDate.isBefore(fromDate)) {
      throw ValidationException("toDate must be on or after fromDate")
    }
    if (page < 0 || size !in 1..MAX_RECORDS) {
      throw ValidationException("page must be non-negative and size must be between 1 and $MAX_RECORDS")
    }
    return PagedModel(visitRepository.findVisitReferences(fromDate, toDate, prisonerId, prisonCode, visitStatus, visitType, PageRequest.of(page, size)))
  }

  private fun findVisitsOrderByDateAndTime(visitFilter: VisitFilter, pageable: Pageable): Page<Visit> = visitRepository.findVisitsOrderByDateAndTime(
    prisonerId = visitFilter.prisonerId,
    prisonCode = visitFilter.prisonCode,
    visitStatusList = visitFilter.visitStatusList.ifEmpty { null },
    visitStartDate = visitFilter.visitStartDate,
    visitEndDate = visitFilter.visitEndDate,
    pageable = pageable,
  )

  @Transactional(readOnly = true)
  fun findVisitsBySessionTemplateFilterPageableDescending(
    sessionTemplateReference: String?,
    fromDate: LocalDate,
    toDate: LocalDate,
    visitStatusList: List<VisitStatus>,
    visitRestrictions: List<VisitRestriction>?,
    prisonCode: String,
    pageablePage: Int? = null,
    pageableSize: Int? = null,
  ): Page<VisitPreviewDto> {
    val page: Pageable = PageRequest.of(pageablePage ?: 0, pageableSize ?: MAX_RECORDS)

    val results = if (sessionTemplateReference != null) {
      visitRepository.findVisitsBySessionTemplateReference(
        sessionTemplateReference = sessionTemplateReference,
        fromDate = fromDate,
        toDate = toDate,
        visitStatusList = visitStatusList.ifEmpty { null },
        visitRestrictions = visitRestrictions,
        prisonCode = prisonCode,
      )
    } else {
      visitRepository.findVisitsWithNoSessionTemplateReference(
        fromDate = fromDate,
        toDate = toDate,
        visitStatusList = visitStatusList.ifEmpty { null },
        visitRestrictions = visitRestrictions,
        prisonCode = prisonCode,
      )
    }

    val visits = results
      .map { visit ->
        VisitPreviewDto(
          visit,
          eventAuditService.getLastEventForBookingOrMigration(visit.reference)?.createTimestamp,
        )
      }
      .sortedWith(compareByDescending(nullsFirst()) { it.firstBookedDateTime })

    return PageImpl(visits, page, visits.size.toLong())
  }

  private fun processBookingEvents(
    bookedVisitDto: VisitDto,
    bookingRequestDto: BookingRequestDto,
  ): VisitDto {
    val eventType = if (bookingRequestDto.isRequestBooking == true) {
      EventAuditType.REQUESTED_VISIT
    } else {
      EventAuditType.BOOKED_VISIT
    }

    val bookingEventAuditDto = visitEventAuditService.updateVisitApplicationAndSaveEvent(bookedVisitDto, bookingRequestDto, eventType, text = null, auditAttributes = emptyMap())

    telemetryClientService.trackBookingEvent(bookedVisitDto, bookingEventAuditDto, bookingRequestDto)

    val snsDomainEventPublishDto = SnsDomainEventPublishDto(
      bookedVisitDto.reference,
      bookedVisitDto.createdTimestamp,
      bookedVisitDto.modifiedTimestamp,
      bookedVisitDto.prisonerId,
      bookingEventAuditDto.id,
      bookedVisitDto.visitType,
    )
    snsService.sendVisitBookedEvent(snsDomainEventPublishDto)

    return bookedVisitDto
  }

  private fun processCreateVisitFromExternalSystemEvents(
    bookedVisitDto: VisitDto,
    createVisitFromExternalSystemDto: CreateVisitFromExternalSystemDto,
    actionedBy: String?,
    userType: UserType,
  ): VisitDto {
    val bookingEventAuditDto = visitEventAuditService.saveBookingEventAudit(
      actionedByValue = actionedBy,
      visit = bookedVisitDto,
      type = EventAuditType.BOOKED_VISIT,
      applicationMethodType = createVisitFromExternalSystemDto.applicationMethodType ?: ApplicationMethodType.BY_PRISONER,
      userType = userType,
      auditAttributes = emptyMap(),
    )

    telemetryClientService.trackBookingEvent(bookedVisitDto, bookingEventAuditDto, bookingRequestDto = null)

    val snsDomainEventPublishDto = SnsDomainEventPublishDto(
      bookedVisitDto.reference,
      bookedVisitDto.createdTimestamp,
      bookedVisitDto.modifiedTimestamp,
      bookedVisitDto.prisonerId,
      bookingEventAuditDto.id,
      bookedVisitDto.visitType,
    )
    snsService.sendVisitBookedEvent(snsDomainEventPublishDto)

    return bookedVisitDto
  }

  private fun processUpdateVisitFromExternalSystemEvents(
    existingVisitDto: VisitDto,
    updatedVisitDto: VisitDto,
    updateVisitFromExternalSystemDto: UpdateVisitFromExternalSystemDto,
    actionedBy: String?,
    userType: UserType,
  ): VisitDto {
    val bookingEventAuditDto = visitEventAuditService.saveBookingEventAudit(
      actionedByValue = actionedBy,
      visit = updatedVisitDto,
      type = EventAuditType.UPDATED_VISIT,
      applicationMethodType = updateVisitFromExternalSystemDto.applicationMethodType ?: ApplicationMethodType.BY_PRISONER,
      userType = userType,
      auditAttributes = updateVisitSummaryUtil.getUpdateVisitAuditAttributes(visitDtoAfterUpdate = updatedVisitDto, visitDtoBeforeUpdate = existingVisitDto),
    )

    telemetryClientService.trackUpdateBookingEvent(existingVisitDto, updatedVisitDto, bookingEventAuditDto)

    val snsDomainEventPublishDto = SnsDomainEventPublishDto(
      updatedVisitDto.reference,
      updatedVisitDto.createdTimestamp,
      updatedVisitDto.modifiedTimestamp,
      updatedVisitDto.prisonerId,
      bookingEventAuditDto.id,
      updatedVisitDto.visitType,
    )
    snsService.sendChangedVisitBookedEvent(snsDomainEventPublishDto)

    return updatedVisitDto
  }

  private fun processUpdateBookingEvents(
    visitBeforeUpdate: VisitDto?,
    visitAfterUpdate: VisitDto,
    bookingRequestDto: BookingRequestDto,
  ) {
    val updateText = visitBeforeUpdate?.let {
      updateVisitSummaryUtil.getDiff(visitDtoAfterUpdate = visitAfterUpdate, visitDtoBeforeUpdate = visitBeforeUpdate)
    }
    val updateAttributes = if (visitBeforeUpdate != null) {
      updateVisitSummaryUtil.getUpdateVisitAuditAttributes(visitDtoAfterUpdate = visitAfterUpdate, visitDtoBeforeUpdate = visitBeforeUpdate)
    } else {
      emptyMap()
    }

    val updatedEventAuditDto = visitEventAuditService.updateVisitApplicationAndSaveEvent(visitAfterUpdate, bookingRequestDto, EventAuditType.UPDATED_VISIT, text = updateText, auditAttributes = updateAttributes)

    telemetryClientService.trackUpdateBookingEvent(visitBeforeUpdate, visitAfterUpdate, updatedEventAuditDto, bookingRequestDto)

    val snsDomainEventPublishDto = SnsDomainEventPublishDto(
      visitAfterUpdate.reference,
      visitAfterUpdate.createdTimestamp,
      visitAfterUpdate.modifiedTimestamp,
      visitAfterUpdate.prisonerId,
      updatedEventAuditDto.id,
      visitAfterUpdate.visitType,
    )
    snsService.sendChangedVisitBookedEvent(snsDomainEventPublishDto)
  }

  private fun processCancelEvents(
    visitDto: VisitDto,
    actionedBy: String?,
    userType: UserType,
    applicationMethodType: ApplicationMethodType,
  ): VisitDto {
    val cancelledEventAuditDto = visitEventAuditService.saveCancelledEventAudit(actionedBy, userType, applicationMethodType, visitDto)

    telemetryClientService.trackCancelBookingEvent(visitDto, cancelledEventAuditDto)

    val snsDomainEventPublishDto = SnsDomainEventPublishDto(
      visitDto.reference,
      visitDto.createdTimestamp,
      visitDto.modifiedTimestamp,
      visitDto.prisonerId,
      cancelledEventAuditDto.id,
      visitDto.visitType,
    )
    snsService.sendVisitCancelledEvent(snsDomainEventPublishDto)

    // delete all visit notifications and any paired notifications for the cancelled visit from the visit notifications table
    val unFlagEventReason = if (visitDto.visitSubStatus == VisitSubStatus.WITHDRAWN) {
      UnFlagEventReason.REQUESTED_VISIT_WITHDRAWN
    } else {
      UnFlagEventReason.VISIT_CANCELLED
    }
    visitNotificationTransactionalService.deleteVisitAndPairedNotificationEvents(visitDto.reference, reason = unFlagEventReason)

    return visitDto
  }

  @Transactional(readOnly = true)
  fun getBookedVisitsForDate(prisonCode: String, date: LocalDate): List<VisitDto> = visitRepository.findBookedVisitsForDate(prisonCode, date).map { visitDtoBuilder.build(it) }

  @Transactional(readOnly = true)
  fun getBookedVisitsBySessionForDate(sessionTemplateReference: String, date: LocalDate): List<VisitDto> = visitRepository.findBookedVisitsBySessionForDate(sessionTemplateReference, date).map { visitDtoBuilder.build(it) }

  @Transactional(readOnly = true)
  fun getBookedVisits(
    prisonerNumber: String,
    prisonCode: String,
    visitDate: LocalDate,
  ): List<VisitDto> = visitRepository.findBookedVisits(
    prisonerId = prisonerNumber,
    prisonCode = prisonCode,
    visitDate = visitDate,
  ).map { visitDtoBuilder.build(it) }

  @Transactional(readOnly = true)
  fun getVisitByReference(reference: String): VisitDto {
    val visitEntity = visitRepository.findByReference(reference) ?: throw VisitNotFoundException("Visit reference $reference not found")
    return visitDtoBuilder.build(visitEntity)
  }

  @Transactional(readOnly = true)
  fun getBookedVisitByReference(reference: String): VisitDto {
    val visitEntity = visitRepository.findBookedVisit(reference) ?: throw VisitNotFoundException("Booked visit with reference $reference not found")
    return visitDtoBuilder.build(visitEntity)
  }

  @Transactional(readOnly = true)
  fun getHistoryByReference(bookingReference: String): List<EventAuditDto> = eventAuditService.findByBookingReferenceOrderById(bookingReference)

  @Transactional(readOnly = true)
  fun getFutureVisitsBy(
    prisonerNumber: String,
    prisonCode: String? = null,
    startDateTime: LocalDateTime = LocalDateTime.now(),
    endDateTime: LocalDateTime? = null,
  ): List<VisitDto> = visitRepository.getVisits(prisonerNumber, prisonCode, startDateTime, endDateTime).map { visitDtoBuilder.build(it) }

  @Transactional(readOnly = true)
  fun getVisitsThatOverlapProvidedTimeWindow(
    prisonerNumber: String,
    prisonCode: String,
    startDateTime: LocalDateTime,
    endDateTime: LocalDateTime,
  ): List<VisitDto> = visitRepository.getVisitsInTimeWindow(prisonerNumber, prisonCode, startDateTime, endDateTime).map { visitDtoBuilder.build(it) }

  @Transactional(readOnly = true)
  fun getFutureBookedVisits(
    prisonerNumber: String,
    prisonCode: String? = null,
    startDateTime: LocalDateTime = LocalDateTime.now(),
    endDateTime: LocalDateTime? = null,
  ): List<VisitDto> = visitRepository.getBookedVisits(prisonerNumber, prisonCode, startDateTime, endDateTime).map { visitDtoBuilder.build(it) }

  @Transactional(readOnly = true)
  fun getFutureBookedVisitsExcludingRequestVisits(
    prisonerNumber: String,
    prisonCode: String? = null,
    startDateTime: LocalDateTime = LocalDateTime.now(),
    endDateTime: LocalDateTime? = null,
  ): List<VisitDto> = visitRepository.getBookedVisitsExcludingRequestVisits(prisonerNumber, prisonCode, startDateTime, endDateTime).map { visitDtoBuilder.build(it) }

  @Transactional
  fun getFutureVisitsByVisitorId(
    visitorId: String,
    prisonerId: String? = null,
    startDateTime: LocalDateTime = LocalDateTime.now(),
    endDateTime: LocalDateTime? = null,
  ): List<VisitDto> = visitRepository.getFutureVisitsByVisitorId(visitorId, prisonerId, startDateTime, endDateTime).map { visitDtoBuilder.build(it) }

  @Transactional
  fun getFutureBookedVisitsExcludingPrisonAndExcludingRequestVisits(
    prisonerNumber: String,
    excludedPrisonCode: String,
  ): List<VisitDto> = this.visitRepository.getFutureBookedVisitsExcludingPrisonAndExcludingRequestVisits(prisonerNumber, excludedPrisonCode).map { visitDtoBuilder.build(it) }

  @Transactional
  fun findFutureVisitsBySessionPrisoner(prisonerNumber: String): List<VisitDto> = getFutureVisitsBy(prisonerNumber = prisonerNumber)

  @Transactional
  fun getVisitReferenceByClientReference(clientReference: String): List<String> {
    val visitReference = visitRepository.getVisitReferenceByExternalSystemClientReference(clientReference)
    if (visitReference.isEmpty()) {
      throw VisitNotFoundException("Visit not found for external client reference")
    }
    return visitReference
  }

  @Transactional
  fun updateVisitFromExternalSystem(
    bookingReference: String,
    updateVisitFromExternalSystemDto: UpdateVisitFromExternalSystemDto,
  ): VisitDto {
    val userType = updateVisitFromExternalSystemDto.userType ?: UserType.PRISONER
    validateExternalVisitActionedBy(updateVisitFromExternalSystemDto.actionedBy, userType)
    val existingVisit =
      visitRepository.findBookedVisit(bookingReference) ?: throw VisitNotFoundException("Visit $bookingReference not found")
    visitStoreService.validateExternalVisitClient(updateVisitFromExternalSystemDto.clientName, existingVisit)
    val actionedBy = resolveExternalVisitActionedBy(
      updateVisitFromExternalSystemDto.actionedBy,
      userType,
      existingVisit.prisonerId,
    )
    if (existingVisit.visitType != updateVisitFromExternalSystemDto.visitType) {
      throw ValidationException("Visit type cannot be changed")
    }
    val existingVisitDto = visitDtoBuilder.build(existingVisit)

    val updatedVisitDto = visitStoreService.updateVisitFromExternalSystem(updateVisitFromExternalSystemDto, existingVisit)

    return processUpdateVisitFromExternalSystemEvents(existingVisitDto, updatedVisitDto, updateVisitFromExternalSystemDto, actionedBy, userType)
  }

  @Transactional(readOnly = true)
  fun getLastApprovedVisitDatesByVisitor(prisonerId: String, visitorIds: List<Long>): List<VisitorLastApprovedDateDto> {
    LOG.debug("getLastApprovedVisitDatesByVisitor called for prisoner - {}, with visitorIds - {}", prisonerId, visitorIds)

    val lastApprovedDateByVisitorDates = visitRepository.getLastApprovedVisitDatesByVisitor(prisonerId, visitorIds)
    val lastApprovedDateByVisitorDatesList = mutableListOf<VisitorLastApprovedDateDto>()
    visitorIds.forEach { visitorId ->
      // last approved date returned from DB or null
      val lastApprovedDate = lastApprovedDateByVisitorDates.firstOrNull { it.nomisPersonId == visitorId }?.lastApprovedDate
      lastApprovedDateByVisitorDatesList.add(VisitorLastApprovedDateDto(visitorId, lastApprovedDate))
    }

    LOG.debug("getLastApprovedVisitDatesByVisitor called for prisoner - {}, with visitorIds - {}, results - {}", prisonerId, visitorIds, lastApprovedDateByVisitorDatesList)
    return lastApprovedDateByVisitorDatesList
  }

  @Transactional(readOnly = true)
  fun getAllVisitsForPrisoner(prisonerId: String): List<VisitDto> {
    LOG.debug("Get all visits for prisoner - {}", prisonerId)

    // get all visits - past, present, booked, cancelled or completed for a prisoner
    return visitRepository.findByPrisonerId(prisonerId).map { visitDtoBuilder.build(it) }
  }

  fun updateVisitsPrisonerIdPostMerge(oldPrisonerId: String, newPrisonerId: String) {
    // update all visits from oldPrisonerId to newPrisonerId post merge
    visitRepository.updatePrisonerId(oldPrisonerId = oldPrisonerId, newPrisonerId = newPrisonerId)
  }
}
