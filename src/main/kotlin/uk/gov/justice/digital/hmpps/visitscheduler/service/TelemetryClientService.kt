package uk.gov.justice.digital.hmpps.visitscheduler.service

import com.microsoft.applicationinsights.TelemetryClient
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Service
import tools.jackson.databind.ObjectMapper
import uk.gov.justice.digital.hmpps.visitscheduler.dto.BookingRequestDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.BookingRequestVisitorDetailsDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.ExcludeDateDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.PrisonDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.RecordVisitAttendanceDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.UpdatePrisonDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.VisitDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.VisitVisitorDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.application.ApplicationDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.audit.EventAuditDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.EventAuditType.REQUESTED_VISIT_AUTO_REJECTED
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.EventAuditType.REQUESTED_VISIT_REJECTED
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.NotificationEventType
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.SessionConflict
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.TelemetryVisitEvents
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.TelemetryVisitEvents.ADD_PRISON_EXCLUDE_DATE_EVENT
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.TelemetryVisitEvents.ADD_SESSION_EXCLUDE_DATE_EVENT
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.TelemetryVisitEvents.APPLICATION_DELETED_EVENT
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.TelemetryVisitEvents.APPLICATION_SLOT_CHANGED_EVENT
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.TelemetryVisitEvents.FLAGGED_VISIT_EVENT
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.TelemetryVisitEvents.PRISON_CONFIG_UPDATED_EVENT
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.TelemetryVisitEvents.REMOVE_PRISON_EXCLUDE_DATE_EVENT
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.TelemetryVisitEvents.REMOVE_SESSION_EXCLUDE_DATE_EVENT
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.TelemetryVisitEvents.UNFLAGGED_VISIT_EVENT
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.TelemetryVisitEvents.VISIT_BOOKED_EVENT
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.TelemetryVisitEvents.VISIT_CANCELLED_EVENT
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.TelemetryVisitEvents.VISIT_CHANGED_EVENT
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.TelemetryVisitEvents.VISIT_COMPLETED_EVENT
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.TelemetryVisitEvents.VISIT_REQUESTED_EVENT
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.TelemetryVisitEvents.VISIT_REQUEST_APPROVED_EVENT
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.TelemetryVisitEvents.VISIT_REQUEST_REJECTED_EVENT
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.TelemetryVisitEvents.VISIT_SLOT_RESERVED_EVENT
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.UnFlagEventReason
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitSearchSubject
import uk.gov.justice.digital.hmpps.visitscheduler.dto.reporting.OverbookedSessionsDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.reporting.SessionVisitCountsByDateDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.sessions.AdditionalSessionConflictInfoDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.sessions.SessionConflictAttribute
import uk.gov.justice.digital.hmpps.visitscheduler.dto.sessions.VisitSessionDto
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

@Service
class TelemetryClientService(
  private val telemetryClient: TelemetryClient,
  @param:Qualifier("objectMapper")
  private val objectMapper: ObjectMapper,
) {

  companion object {
    val LOG: Logger = LoggerFactory.getLogger(this::class.java)
  }

  @Lazy
  @Autowired
  private lateinit var visitEventAuditService: VisitEventAuditService

  fun trackUpdateBookingEvent(
    visitBeforeUpdate: VisitDto?,
    visitAfterUpdate: VisitDto,
    eventAudit: EventAuditDto,
    bookingRequestDto: BookingRequestDto? = null,
  ) {
    trackEvent(
      VISIT_BOOKED_EVENT,
      createBookedVisitTrackData(visitBeforeUpdate, visitAfterUpdate, eventAudit, true, bookingRequestDto?.visitorDetails),
    )
  }

  fun trackBookingEvent(
    bookedVisitDto: VisitDto,
    eventAuditDto: EventAuditDto,
    bookingRequestDto: BookingRequestDto?,
  ) {
    val isRequestBooking = (bookingRequestDto?.isRequestBooking == true)
    val eventType = if (isRequestBooking) {
      VISIT_REQUESTED_EVENT
    } else {
      VISIT_BOOKED_EVENT
    }

    trackEvent(
      eventType,
      createBookedVisitTrackData(null, bookedVisitDto, eventAuditDto, false, bookingRequestDto?.visitorDetails),
    )
  }

  fun trackVisitCompletedEvent(visit: VisitDto, requestDto: RecordVisitAttendanceDto, isUpdate: Boolean) {
    val details = visit.attendanceDetails
    val search = details?.search
    val visitDate = visit.startTimestamp.toLocalDate()

    val visitorsByAttendance = visit.visitors.groupingBy { it.attended }.eachCount()
    val attendanceByVisitor: Map<String, Boolean?> =
      visit.visitors.associate { it.nomisPersonId.toString() to it.attended }

    trackEvent(
      VISIT_COMPLETED_EVENT,
      mapOf(
        "reference" to visit.reference,
        "visitType" to visit.visitType.name,
        "prisonId" to visit.prisonCode,
        "prisonerId" to visit.prisonerId,
        "visitStatus" to visit.visitStatus.name,
        "visitSubStatus" to visit.visitSubStatus.name,
        "isUpdated" to isUpdate.toString(),
        "visitorAttendance" to objectMapper.writeValueAsString(attendanceByVisitor),
        "actionedBy" to requestDto.actionedBy,
        "visitorsAttendedCount" to visitorsByAttendance.getOrDefault(true, 0).toString(),
        "visitorsDidNotAttendCount" to visitorsByAttendance.getOrDefault(false, 0).toString(),
        "visitorsAttendanceNotRecordedCount" to visitorsByAttendance.getOrDefault(null, 0).toString(),
        "outcomeStatus" to (visit.outcomeStatus?.name).toString(),
        "prisonerSearch" to (search?.takeIf { it.subject == VisitSearchSubject.PRISONER }?.type?.name ?: "NOT_ENTERED"),
        "visitorSearch" to (search?.takeIf { it.subject == VisitSearchSubject.VISITORS }?.type?.name ?: "NOT_ENTERED"),
        "startTimeRecorded" to (details?.actualStartTime?.let { formatDateTimeToString(visitDate.atTime(it)) } ?: "null"),
        "endTimeRecorded" to (details?.actualEndTime?.let { formatDateTimeToString(visitDate.atTime(it)) } ?: "null"),
        "balanceReimbursed" to (details?.voRefund).toString(),
      ),
    )
  }

  fun trackVisitAttendanceMigratedEvent(visit: VisitDto, nomisVisitId: Long) {
    trackEvent(
      TelemetryVisitEvents.VISIT_ATTENDANCE_MIGRATED_EVENT,
      mapOf(
        "bookingReference" to visit.reference,
        "nomisVisitId" to nomisVisitId.toString(),
        "visitSubStatus" to visit.visitSubStatus.name,
        "outcomeStatus" to visit.outcomeStatus.toString(),
      ),
    )
  }

  fun trackEventVisitChanged(applicationDto: ApplicationDto, bookingReference: String, eventAudit: EventAuditDto) {
    trackEvent(
      if (applicationDto.reserved) VISIT_SLOT_RESERVED_EVENT else VISIT_CHANGED_EVENT,
      createApplicationTrackData(
        applicationDto,
        bookingReference,
        eventAudit,
      ),
    )
  }

  fun trackEventApplicationReserved(applicationDto: ApplicationDto, eventAudit: EventAuditDto) {
    trackEvent(
      VISIT_SLOT_RESERVED_EVENT,
      createApplicationTrackData(
        applicationDto,
        eventAudit = eventAudit,
      ),
    )
  }

  fun trackEventApplicationDeleted(applicationDto: ApplicationDto) {
    trackEvent(
      APPLICATION_DELETED_EVENT,
      createApplicationTrackData(applicationDto),
    )
  }

  fun trackEventApplicationSlotChanged(applicationDto: ApplicationDto, bookingReference: String? = null) {
    val telemetryData = HashMap<String, String>()
    telemetryData["applicationReference"] = applicationDto.reference
    telemetryData["reservedSlot"] = applicationDto.reserved.toString()
    telemetryData["visitRestriction"] = applicationDto.visitRestriction.name
    bookingReference?.let {
      telemetryData["bookingReference"] = bookingReference
    }

    trackEvent(
      APPLICATION_SLOT_CHANGED_EVENT,
      telemetryData,
    )
  }

  fun trackCancelBookingEvent(
    visitDto: VisitDto,
    eventAudit: EventAuditDto,
  ) {
    val eventsMap = createCancelVisitTrackData(visitDto, eventAudit)
    trackEvent(VISIT_CANCELLED_EVENT, eventsMap)
  }

  fun trackFlagNotificationEvent(
    visit: VisitDto,
    bookingEventAudit: EventAuditDto?,
    type: NotificationEventType,
  ) {
    val data = createFlagData(visit, bookingEventAudit, type)
    trackEvent(FLAGGED_VISIT_EVENT, data)
  }

  fun trackUnFlagVisitNotificationEvent(
    visitReference: String,
    notificationEventTypesUnflagged: String,
    reason: UnFlagEventReason,
    reasonText: String?,
  ) {
    val data = createUnFlagData(visitReference, notificationEventTypesUnflagged, reason, reasonText)
    trackEvent(UNFLAGGED_VISIT_EVENT, data)
  }

  fun trackVisitCountsEvent(sessionReport: SessionVisitCountsByDateDto) {
    val event = createVisitCountTelemetryData(sessionReport)
    trackEvent(TelemetryVisitEvents.VISIT_COUNTS_REPORT, event)
  }

  fun trackOverbookedSessionsEvent(overbookedSession: OverbookedSessionsDto) {
    val event = createOverbookedSessionTelemetryData(overbookedSession)
    trackEvent(TelemetryVisitEvents.OVERBOOKED_SESSION_REPORT, event)
  }

  fun trackFlaggedVisitEvent(visit: VisitDto, reason: String) {
    val visitTrackEvent = createFlaggedVisitTrackEvent(visit, reason)
    trackEvent(FLAGGED_VISIT_EVENT, visitTrackEvent)
  }

  fun trackAddPrisonExcludeDateEvent(prisonCode: String, excludeDateDto: ExcludeDateDto) {
    val visitTrackEvent = createPrisonExcludeDateEventData(prisonCode, excludeDateDto)
    trackEvent(ADD_PRISON_EXCLUDE_DATE_EVENT, visitTrackEvent)
  }

  fun trackRemovePrisonExcludeDateEvent(prisonCode: String, excludeDateDto: ExcludeDateDto) {
    val visitTrackEvent = createPrisonExcludeDateEventData(prisonCode, excludeDateDto)
    trackEvent(REMOVE_PRISON_EXCLUDE_DATE_EVENT, visitTrackEvent)
  }

  fun trackAddSessionExcludeDateEvent(sessionTemplateReference: String, prisonCode: String, excludeDateDto: ExcludeDateDto) {
    val visitTrackEvent = createSessionExcludeDateEventData(sessionTemplateReference = sessionTemplateReference, prisonCode = prisonCode, excludeDateDto = excludeDateDto)
    trackEvent(ADD_SESSION_EXCLUDE_DATE_EVENT, visitTrackEvent)
  }

  fun trackRemoveSessionExcludeDateEvent(sessionTemplateReference: String, prisonCode: String, excludeDateDto: ExcludeDateDto) {
    val visitTrackEvent = createSessionExcludeDateEventData(sessionTemplateReference = sessionTemplateReference, prisonCode = prisonCode, excludeDateDto = excludeDateDto)
    trackEvent(REMOVE_SESSION_EXCLUDE_DATE_EVENT, visitTrackEvent)
  }

  fun trackUpdatePrisonConfigEvent(beforePrisonConfig: PrisonDto, afterPrisonConfig: UpdatePrisonDto) {
    val eventProperties = mutableMapOf<String, String>()
    eventProperties["prisonId"] = beforePrisonConfig.code

    afterPrisonConfig.maxTotalVisitors?.let {
      eventProperties["beforeMaxTotalVisitors"] = beforePrisonConfig.maxTotalVisitors.toString()
      eventProperties["afterMaxTotalVisitors"] = afterPrisonConfig.maxTotalVisitors.toString()
    }

    afterPrisonConfig.maxAdultVisitors?.let {
      eventProperties["beforeMaxAdultVisitor"] = beforePrisonConfig.maxAdultVisitors.toString()
      eventProperties["afterMaxAdultVisitor"] = afterPrisonConfig.maxAdultVisitors.toString()
    }

    afterPrisonConfig.maxChildVisitors?.let {
      eventProperties["beforeMaxChildVisitors"] = beforePrisonConfig.maxChildVisitors.toString()
      eventProperties["afterMaxChildVisitors"] = afterPrisonConfig.maxChildVisitors.toString()
    }

    afterPrisonConfig.adultAgeYears?.let {
      eventProperties["beforeAdultAgeYears"] = beforePrisonConfig.adultAgeYears.toString()
      eventProperties["afterAdultAgeYears"] = afterPrisonConfig.adultAgeYears.toString()
    }

    afterPrisonConfig.weekStartDay?.let {
      eventProperties["beforeWeekStartDay"] = beforePrisonConfig.weekStartDay.toString()
      eventProperties["afterWeekStartDay"] = afterPrisonConfig.weekStartDay.toString()
    }

    afterPrisonConfig.remandVisitLimitPerWeek?.let {
      eventProperties["beforeRemandVisitLimitPerWeek"] = beforePrisonConfig.remandVisitLimitPerWeek.toString()
      eventProperties["afterRemandVisitLimitPerWeek"] = afterPrisonConfig.remandVisitLimitPerWeek.toString()
    }

    // TODO - look at client update telemetry events
    trackEvent(PRISON_CONFIG_UPDATED_EVENT, eventProperties)
  }

  fun trackVisitRequestApprovedOrRejectedEvent(
    bookedVisitDto: VisitDto,
    eventAuditDto: EventAuditDto,
    visitApproved: Boolean,
  ) {
    val eventName = if (visitApproved) {
      VISIT_REQUEST_APPROVED_EVENT
    } else {
      VISIT_REQUEST_REJECTED_EVENT
    }

    trackEvent(
      eventName,
      createVisitRequestApprovedOrRejectedTrackData(bookedVisitDto, eventAuditDto),
    )
  }

  fun trackVisitRequestAutoRejectedEvent(
    bookedVisitDto: VisitDto,
    eventAuditDto: EventAuditDto,
  ) {
    trackEvent(
      TelemetryVisitEvents.VISIT_REQUEST_AUTO_REJECTED_EVENT,
      createVisitRequestApprovedOrRejectedTrackData(bookedVisitDto, eventAuditDto),
    )
  }

  fun trackUnavailableNonAssociationSessions(prisonerId: String, prisonCode: String, nonAssociationVisitSessions: List<VisitSessionDto>) {
    val nonAssociationSessionsData = mutableMapOf<String, String>()
    nonAssociationSessionsData["prisonerId"] = prisonerId
    nonAssociationSessionsData["prisonId"] = prisonCode
    nonAssociationSessionsData["totalSessionsUnavailable"] = nonAssociationVisitSessions.size.toString()
    val nonAssociationVisitSessionsData = createNonAssociationSessionData(nonAssociationVisitSessions)
    nonAssociationSessionsData["nonAssociationData"] = objectMapper.writeValueAsString(nonAssociationVisitSessionsData)
    trackEvent(TelemetryVisitEvents.NON_ASSOCIATION_SESSION, nonAssociationSessionsData)
  }

  private fun trackEvent(visitEvent: TelemetryVisitEvents, properties: Map<String, String>) {
    try {
      telemetryClient.trackEvent(visitEvent.eventName, properties, null)
    } catch (e: RuntimeException) {
      LOG.error("Error occurred in call to telemetry client to log event - $e.toString()")
    }
  }

  private fun createVisitCountTelemetryData(
    sessionReport: SessionVisitCountsByDateDto,
  ): Map<String, String> {
    val reportEvent = mutableMapOf<String, String>()
    reportEvent["reportDate"] = formatDateToString(sessionReport.reportDate)
    reportEvent["prisonCode"] = sessionReport.prisonCode
    reportEvent["blockedDate"] = sessionReport.isBlockedDate.toString()
    reportEvent["hasSessions"] = sessionReport.hasSessionsOnDate.toString()

    sessionReport.visitCountBySession?.let { visitCountBySession ->
      with(visitCountBySession) {
        reportEvent["sessionStart"] = formatTimeToString(sessionTimeSlot.startTime)
        reportEvent["sessionEnd"] = formatTimeToString(sessionTimeSlot.endTime)
        reportEvent["openCapacity"] = sessionCapacity.open.toString()
        reportEvent["closedCapacity"] = sessionCapacity.closed.toString()
        reportEvent["visitType"] = visitType.toString()
        reportEvent["openBooked"] = openBookedCount.toString()
        reportEvent["openBookedVisitors"] = openBookedVisitorsCount.toString()
        reportEvent["closedBooked"] = closedBookedCount.toString()
        reportEvent["closedBookedVisitors"] = closedBookedVisitorsCount.toString()
        reportEvent["openCancelled"] = openCancelledCount.toString()
        reportEvent["closedCancelled"] = closedCancelledCount.toString()
        reportEvent["openCompleted"] = openCompletedCount.toString()
        reportEvent["openCompletedVisitors"] = openCompletedVisitorsCount.toString()
        reportEvent["closedCompleted"] = closedCompletedCount.toString()
        reportEvent["closedCompletedVisitors"] = closedCompletedVisitorsCount.toString()
        reportEvent["visitRoom"] = visitRoom
      }
    }

    return reportEvent.toMap()
  }

  private fun createOverbookedSessionTelemetryData(
    overbookedSession: OverbookedSessionsDto,
  ): Map<String, String> {
    val reportEvent = mutableMapOf<String, String>()
    with(overbookedSession) {
      reportEvent["sessionDate"] = formatDateToString(sessionDate)
      reportEvent["prisonId"] = prisonCode
      reportEvent["sessionStart"] = formatTimeToString(sessionTimeSlot.startTime)
      reportEvent["sessionEnd"] = formatTimeToString(sessionTimeSlot.endTime)
      reportEvent["openCapacity"] = sessionCapacity.open.toString()
      reportEvent["closedCapacity"] = sessionCapacity.closed.toString()
      reportEvent["openVisits"] = openCount.toString()
      reportEvent["closedVisits"] = closedCount.toString()
    }

    return reportEvent.toMap()
  }

  private fun createCancelVisitTrackData(
    visitDto: VisitDto,
    eventAudit: EventAuditDto,
  ): MutableMap<String, String> {
    val data = createDefaultVisitData(visitDto)
    createEventAuditData(eventAudit, data)
    visitDto.outcomeStatus?.let {
      data.put("outcomeStatus", it.name)
    }
    return data
  }

  private fun createBookedVisitTrackData(
    visitDtoBeforeUpdate: VisitDto?,
    visitDto: VisitDto,
    eventAudit: EventAuditDto,
    isUpdate: Boolean = false,
    visitorDetails: Set<BookingRequestVisitorDetailsDto>? = null,
  ): MutableMap<String, String> {
    val data = createDefaultVisitData(visitDto, visitorDetails)
    data["isUpdated"] = isUpdate.toString()
    visitDto.visitorSupport?.let {
      data.put("supportRequired", it.description)
    }
    if (visitDtoBeforeUpdate != null) {
      data.putAll(getAdditionalDataForUpdate(visitDtoBeforeUpdate, visitDto))
    }

    createEventAuditData(eventAudit, data)

    return data
  }

  private fun createVisitRequestApprovedOrRejectedTrackData(
    visitDto: VisitDto,
    eventAudit: EventAuditDto,
  ): MutableMap<String, String> {
    val data = createDefaultVisitData(visitDto)

    eventAudit.text?.let {
      when (eventAudit.type) {
        REQUESTED_VISIT_AUTO_REJECTED -> data["autoRejectionReason"] = it
        REQUESTED_VISIT_REJECTED -> data["rejectionReason"] = it
        else -> {}
      }
    }

    createEventAuditData(eventAudit, data)

    return data
  }

  private fun createFlaggedVisitTrackEvent(visit: VisitDto, reason: String): MutableMap<String, String> {
    val flagVisitMap = mutableMapOf(
      "reference" to visit.reference,
      "prisonerId" to visit.prisonerId,
      "prisonId" to visit.prisonCode,
      "visitType" to visit.visitType.name,
      "visitRestriction" to visit.visitRestriction.name,
      "visitStart" to formatDateTimeToString(visit.startTimestamp),
      "visitEnd" to formatDateTimeToString(visit.endTimestamp),
      "visitStatus" to visit.visitStatus.name,
      "reviewType" to "flag-visits-report",
      "additionalInformation" to reason,
    )

    val eventAudit = visitEventAuditService.getLastEventForBooking(visit.reference)
    createEventAuditData(eventAudit, flagVisitMap)

    return flagVisitMap
  }

  private fun createApplicationTrackData(
    applicationDto: ApplicationDto,
    visitReference: String? = null,
    eventAudit: EventAuditDto? = null,
  ): MutableMap<String, String> {
    val data = mutableMapOf(
      "reference" to (visitReference ?: ""),
      "applicationReference" to applicationDto.reference,
      "prisonerId" to applicationDto.prisonerId,
      "prisonId" to applicationDto.prisonCode,
      "visitType" to applicationDto.visitType.name,
      "visitRestriction" to applicationDto.visitRestriction.name,
      "visitStart" to formatDateTimeToString(applicationDto.startTimestamp),
      "visitEnd" to formatDateTimeToString(applicationDto.endTimestamp),
      "reserved" to applicationDto.reserved.toString(),
      "userType" to applicationDto.userType.toString(),
    )

    createEventAuditData(eventAudit, data)

    return data
  }

  private fun createFlagData(
    visitDto: VisitDto,
    bookingEventAudit: EventAuditDto?,
    notificationEventType: NotificationEventType,
  ): MutableMap<String, String> {
    val data = createDefaultVisitData(visitDto)
    data["reviewType"] = notificationEventType.reviewType
    bookingEventAudit?.let {
      data["visitBooked"] = formatDateTimeToString(it.createTimestamp)
    }
    createEventAuditData(bookingEventAudit, data)
    return data
  }

  private fun createDefaultVisitData(
    visitDto: VisitDto,
    visitorDetails: Set<BookingRequestVisitorDetailsDto>? = null,
  ): MutableMap<String, String> = mutableMapOf(
    "reference" to visitDto.reference,
    "applicationReference" to (visitDto.applicationReference ?: ""),
    "prisonerId" to visitDto.prisonerId,
    "prisonId" to visitDto.prisonCode,
    "visitStatus" to visitDto.visitStatus.name,
    "visitSubStatus" to visitDto.visitSubStatus.name,
    "visitRestriction" to visitDto.visitRestriction.name,
    "visitStart" to formatDateTimeToString(visitDto.startTimestamp),
    "visitEnd" to formatDateTimeToString(visitDto.endTimestamp),
    "visitType" to visitDto.visitType.name,
    "visitRoom" to visitDto.visitRoom,
    "hasPhoneNumber" to (visitDto.visitContact.telephone != null).toString(),
    "hasEmail" to (visitDto.visitContact.email != null).toString(),
    "languagePreference" to visitDto.visitContact.languagePreference.toString(),
    "totalVisitors" to visitDto.visitors.size.toString(),
    "visitors" to objectMapper.writeValueAsString(createVisitorData(visitDto.visitors, visitorDetails)),
  )

  private fun createUnFlagData(
    visitReference: String,
    notificationEventTypesUnflagged: String,
    reason: UnFlagEventReason,
    reasonText: String? = null,
  ): MutableMap<String, String> {
    val unFlagEventDataMap = mutableMapOf(
      "reference" to visitReference,
      "reason" to reason.desc,
      "reviewTypes" to notificationEventTypesUnflagged,
    )

    reasonText?.let {
      unFlagEventDataMap["text"] = it
    }

    return unFlagEventDataMap
  }

  private fun createEventAuditData(
    eventAudit: EventAuditDto?,
    data: MutableMap<String, String>,
  ) {
    eventAudit?.let {
      it.actionedBy.userName?.let { userName ->
        data["actionedBy"] = userName
      }
      it.actionedBy.bookerReference?.let { bookerReference ->
        data["actionedBy"] = bookerReference
      }
      data["source"] = it.actionedBy.userType.name
      data["applicationMethodType"] = it.applicationMethodType.name
    }
  }

  private fun formatDateTimeToString(dateTime: LocalDateTime): String = dateTime.truncatedTo(ChronoUnit.SECONDS).format(DateTimeFormatter.ISO_DATE_TIME)

  private fun formatTimeToString(time: LocalTime): String = time.truncatedTo(ChronoUnit.SECONDS).format(DateTimeFormatter.ISO_TIME)

  private fun formatDateToString(date: LocalDate): String = date.format(DateTimeFormatter.ISO_DATE)

  private fun createPrisonExcludeDateEventData(
    prisonCode: String,
    excludeDateDto: ExcludeDateDto,
  ): Map<String, String> {
    val excludeDateEvent = mutableMapOf<String, String>()
    excludeDateEvent["prisonId"] = prisonCode
    excludeDateEvent["excludedDate"] = formatDateToString(excludeDateDto.excludeDate)

    excludeDateEvent["actionedBy"] = excludeDateDto.actionedBy
    return excludeDateEvent.toMap()
  }

  private fun createSessionExcludeDateEventData(
    sessionTemplateReference: String,
    prisonCode: String,
    excludeDateDto: ExcludeDateDto,
  ): Map<String, String> {
    val excludeDateEvent = mutableMapOf<String, String>()
    excludeDateEvent["sessionTemplateReference"] = sessionTemplateReference
    excludeDateEvent["prisonCode"] = prisonCode
    excludeDateEvent["excludedDate"] = formatDateToString(excludeDateDto.excludeDate)
    excludeDateEvent["actionedBy"] = excludeDateDto.actionedBy
    return excludeDateEvent.toMap()
  }

  private fun getAdditionalDataForUpdate(
    visitDtoBeforeUpdate: VisitDto,
    visitAfterUpdate: VisitDto,
  ): Map<String, String> {
    val data: MutableMap<String, String> = mutableMapOf()
    val isSessionChanged = visitDtoBeforeUpdate.startTimestamp != visitAfterUpdate.startTimestamp
    data["hasSessionChanged"] = isSessionChanged.toString()
    val isDateChanged = visitDtoBeforeUpdate.startTimestamp.toLocalDate() != visitAfterUpdate.startTimestamp.toLocalDate()
    data["hasDateChanged"] = isDateChanged.toString()
    data["existingVisitSession"] = formatDateTimeToString(visitDtoBeforeUpdate.startTimestamp)
    data["newVisitSession"] = formatDateTimeToString(visitAfterUpdate.startTimestamp)
    val previousVisitors = visitDtoBeforeUpdate.visitors.map { it.nomisPersonId to it.visitContact }
    val updatedVisitors = visitAfterUpdate.visitors.map { it.nomisPersonId to it.visitContact }
    data["hasVisitorsChanged"] = (previousVisitors != updatedVisitors).toString()
    data["hasNeedsChanged"] = (visitDtoBeforeUpdate.visitorSupport != visitAfterUpdate.visitorSupport).toString()
    data["hasContactsChanged"] = (visitDtoBeforeUpdate.visitContact != visitAfterUpdate.visitContact).toString()

    return data.toMap()
  }

  private fun createVisitorData(
    visitors: List<VisitVisitorDto>,
    bookingRequestVisitorDetails: Set<BookingRequestVisitorDetailsDto>? = null,
  ): List<VisitorDetails> = visitors.map { visitor ->
    VisitorDetails(
      visitor.nomisPersonId.toString(),
      bookingRequestVisitorDetails?.firstOrNull { it.visitorId == visitor.nomisPersonId }?.visitorAge,
    )
  }

  private fun createNonAssociationSessionData(visitSessions: List<VisitSessionDto>): List<NonAssociationSessionDetails> {
    val nonAssociationSessions = mutableListOf<NonAssociationSessionDetails>()
    visitSessions.forEach { visitSession ->
      val nonAssociationAttributes = mutableListOf<NonAssociationDetails>()
      visitSession.sessionConflicts.filter { it.sessionConflict == SessionConflict.NON_ASSOCIATION }.forEach { sessionConflict ->
        sessionConflict.additionalAttributes.forEach { attributes ->
          nonAssociationAttributes.add(createNonAssociationAttributesData(attributes))
        }
      }

      nonAssociationSessions.add(
        NonAssociationSessionDetails(
          sessionTemplateReference = visitSession.sessionTemplateReference,
          sessionDate = visitSession.startTimestamp.toLocalDate(),
          sessionStartTime = visitSession.startTimestamp.toLocalTime(),
          sessionEndTime = visitSession.endTimestamp.toLocalTime(),
          nonAssociationDetails = nonAssociationAttributes,
        ),
      )
    }

    return nonAssociationSessions.toList()
  }

  private fun createNonAssociationAttributesData(additionalSessionConflicts: List<AdditionalSessionConflictInfoDto>): NonAssociationDetails {
    val prisonerId = additionalSessionConflicts.first { it.attributeName == SessionConflictAttribute.PRISONER_NUMBER }.attributeValue
    val conflictType = additionalSessionConflicts.first { it.attributeName == SessionConflictAttribute.CONFLICT_TYPE }.attributeValue
    val reference = additionalSessionConflicts.firstOrNull { it.attributeName == SessionConflictAttribute.REFERENCE }?.attributeValue
    val nonAssociationSessionDetails = NonAssociationDetails(
      prisonerId = prisonerId,
      conflictType = conflictType,
      reference = reference,
    )

    return nonAssociationSessionDetails
  }

  data class VisitorDetails(
    val visitorId: String,
    val age: Int?,
  )

  data class NonAssociationSessionDetails(
    val sessionTemplateReference: String,
    val sessionDate: LocalDate,
    val sessionStartTime: LocalTime,
    val sessionEndTime: LocalTime,
    val nonAssociationDetails: List<NonAssociationDetails>,
  )

  data class NonAssociationDetails(
    val prisonerId: String,
    val conflictType: String,
    val reference: String? = null,
  )
}
