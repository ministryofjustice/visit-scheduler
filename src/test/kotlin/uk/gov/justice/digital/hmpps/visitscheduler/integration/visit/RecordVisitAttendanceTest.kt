package uk.gov.justice.digital.hmpps.visitscheduler.integration.visit

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import uk.gov.justice.digital.hmpps.visitscheduler.controller.VISIT_COMPLETE
import uk.gov.justice.digital.hmpps.visitscheduler.dto.ContactDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.RecordVisitAttendanceDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.VisitAttendanceDetailsDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.VisitSearchDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.VisitVisitorDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.VisitorAttendanceDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.OutcomeStatus
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitSearchSubject
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitSearchType
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitStatus
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitSubStatus
import uk.gov.justice.digital.hmpps.visitscheduler.helper.callPut
import uk.gov.justice.digital.hmpps.visitscheduler.helper.callVisitByReference
import uk.gov.justice.digital.hmpps.visitscheduler.helper.callVisitHistoryByReference
import uk.gov.justice.digital.hmpps.visitscheduler.integration.IntegrationTestBase
import uk.gov.justice.digital.hmpps.visitscheduler.model.entity.Visit
import uk.gov.justice.digital.hmpps.visitscheduler.model.entity.session.SessionSlot
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

@DisplayName("PUT $VISIT_COMPLETE")
class RecordVisitAttendanceTest : IntegrationTestBase() {
  private val staffUsername = "STAFF_USER"
  private lateinit var roleVisitSchedulerHttpHeaders: (HttpHeaders) -> Unit

  @BeforeEach
  fun setUp() {
    roleVisitSchedulerHttpHeaders = setAuthorisation(roles = listOf("ROLE_VISIT_SCHEDULER"))
  }

  @Test
  fun `conducted visit saves attendance and returns it through visit details`() {
    // Given
    val visit = createVisit(visitorIds = listOf(1, 2, 3))
    val attendance = conductedAttendance().copy(
      visitors = listOf(VisitorAttendanceDto(2, false), VisitorAttendanceDto(1, true)),
      search = VisitSearchDto(VisitSearchSubject.PRISONER, VisitSearchType.RUBDOWN_LEVEL_A),
      actualStartTime = LocalTime.of(13, 5),
      actualEndTime = LocalTime.of(13, 55),
    )

    // When
    val response = recordAttendance(visit.reference, attendance)

    // Then
    response.expectStatus().isOk
    val completedVisit = getVisitDto(response)
    assertThat(completedVisit.reference).isEqualTo(visit.reference)
    assertThat(completedVisit.visitStatus).isEqualTo(VisitStatus.COMPLETED)
    assertThat(completedVisit.visitSubStatus).isEqualTo(VisitSubStatus.CONDUCTED)
    assertThat(completedVisit.outcomeStatus).isEqualTo(OutcomeStatus.COMPLETED_NORMALLY)
    assertThat(completedVisit.attendanceDetails).isEqualTo(
      VisitAttendanceDetailsDto(
        search = attendance.search,
        actualStartTime = attendance.actualStartTime,
        actualEndTime = attendance.actualEndTime,
      ),
    )
    assertThat(completedVisit.visitors).containsExactlyInAnyOrder(
      VisitVisitorDto(1, false, true),
      VisitVisitorDto(2, false, false),
      VisitVisitorDto(3, false, null),
    )
    val savedVisit = getSavedVisit(visit.reference)
    assertThat(savedVisit.attendanceDetails).isEqualTo(completedVisit.attendanceDetails)
    assertThat(savedVisit.visitors).containsExactlyInAnyOrderElementsOf(completedVisit.visitors)
  }

  @ParameterizedTest
  @ValueSource(booleans = [true, false])
  fun `not conducted visit stores the refund decision without actual times`(voRefund: Boolean) {
    // Given
    val visit = createVisit(visitorIds = listOf(1))
    val attendance = RecordVisitAttendanceDto(
      visitSubStatus = VisitSubStatus.NOT_CONDUCTED,
      outcomeStatus = OutcomeStatus.VISITOR_DID_NOT_ARRIVE,
      actionedBy = staffUsername,
      visitors = listOf(VisitorAttendanceDto(1, false)),
      search = VisitSearchDto(VisitSearchSubject.VISITORS, VisitSearchType.RUBDOWN_LEVEL_A),
      voRefund = voRefund,
    )

    // When
    val response = recordAttendance(visit.reference, attendance)

    // Then
    response.expectStatus().isOk
    val savedVisit = getSavedVisit(visit.reference)
    assertThat(savedVisit.visitStatus).isEqualTo(VisitStatus.COMPLETED)
    assertThat(savedVisit.visitSubStatus).isEqualTo(VisitSubStatus.NOT_CONDUCTED)
    assertThat(savedVisit.outcomeStatus).isEqualTo(OutcomeStatus.VISITOR_DID_NOT_ARRIVE)
    assertThat(savedVisit.attendanceDetails).isEqualTo(VisitAttendanceDetailsDto(search = attendance.search, voRefund = voRefund))
    assertThat(savedVisit.visitors).containsExactly(VisitVisitorDto(1, visitContact = false, attended = false))
  }

  @ParameterizedTest
  @CsvSource("CONDUCTED,COMPLETED_NORMALLY", "NOT_CONDUCTED,NOT_RECORDED")
  fun `only substatus outcome and staff username are required`(subStatus: VisitSubStatus, outcome: OutcomeStatus) {
    val visit = createVisit(visitorIds = listOf(1))

    val response = recordAttendance(visit.reference, RecordVisitAttendanceDto(subStatus, outcome, staffUsername))

    response.expectStatus().isOk
    val completedVisit = getVisitDto(response)
    assertThat(completedVisit.visitStatus).isEqualTo(VisitStatus.COMPLETED)
    assertThat(completedVisit.attendanceDetails).isNull()
    assertThat(completedVisit.visitors).containsExactly(VisitVisitorDto(1, visitContact = false, attended = null))
  }

  @Test
  fun `approved public request can be completed`() {
    val visit = createVisit(subStatus = VisitSubStatus.APPROVED)
    recordAttendance(visit.reference, conductedAttendance()).expectStatus().isOk
  }

  @Test
  fun `subsequent submissions replace details and clear omitted visitor attendance`() {
    val visit = createVisit(visitorIds = listOf(1))
    val attendance = conductedAttendance().copy(
      visitors = listOf(VisitorAttendanceDto(1, true)),
      search = VisitSearchDto(VisitSearchSubject.PRISONER, VisitSearchType.FULL_SEARCH),
      actualStartTime = LocalTime.of(13, 5),
    )
    recordAttendance(visit.reference, attendance).expectStatus().isOk
    recordAttendance(visit.reference, attendance).expectStatus().isOk

    val replacement = RecordVisitAttendanceDto(
      VisitSubStatus.NOT_CONDUCTED,
      OutcomeStatus.PRISONER_REFUSED_TO_ATTEND,
      actionedBy = "CORRECTING_STAFF_USER",
      voRefund = false,
    )
    val response = recordAttendance(visit.reference, replacement)

    response.expectStatus().isOk
    val completedVisit = getVisitDto(response)
    assertThat(completedVisit.visitSubStatus).isEqualTo(VisitSubStatus.NOT_CONDUCTED)
    assertThat(completedVisit.attendanceDetails).isEqualTo(VisitAttendanceDetailsDto(voRefund = false))
    assertThat(completedVisit.visitors).containsExactly(VisitVisitorDto(1, visitContact = false, attended = null))

    callVisitHistoryByReference(webTestClient, visit.reference, roleVisitSchedulerHttpHeaders)
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$[*].type").isEqualTo(listOf("COMPLETED_VISIT", "COMPLETED_VISIT", "COMPLETED_VISIT"))
      .jsonPath("$[*].actionedBy.userName").isEqualTo(listOf(staffUsername, staffUsername, replacement.actionedBy))
      .jsonPath("$[*].actionedBy.userType").isEqualTo(listOf("STAFF", "STAFF", "STAFF"))

    recordAttendance(visit.reference, replacement.copy(voRefund = null)).expectStatus().isOk
    val savedVisit = getSavedVisit(visit.reference)
    assertThat(savedVisit.attendanceDetails).isNull()
    assertThat(savedVisit.visitors).containsExactly(VisitVisitorDto(1, visitContact = false, attended = null))

    recordAttendance(visit.reference, attendance).expectStatus().isOk
    assertThat(getSavedVisit(visit.reference).attendanceDetails?.search).isEqualTo(attendance.search)
  }

  @ParameterizedTest
  @CsvSource("BOOKED,REQUESTED", "CANCELLED,CANCELLED", "CANCELLED,REJECTED")
  fun `ineligible visits are unchanged`(status: VisitStatus, subStatus: VisitSubStatus) {
    val visit = createVisit(status, subStatus)

    recordAttendance(visit.reference, conductedAttendance()).expectStatus().isBadRequest

    val savedVisit = getSavedVisit(visit.reference)
    assertThat(savedVisit.visitStatus).isEqualTo(status)
    assertThat(savedVisit.visitSubStatus).isEqualTo(subStatus)
    assertThat(savedVisit.attendanceDetails).isNull()
  }

  @Test
  fun `attendance cannot be recorded before a booked visit starts`() {
    val visit = createVisit(slotDate = LocalDate.now().plusDays(1))

    val response = recordAttendance(visit.reference, conductedAttendance())

    response.expectStatus().isBadRequest
    assertThat(getErrorResponse(response).developerMessage).contains("before its scheduled start time")
    assertStillBooked(visit)
  }

  @Test
  fun `attendance can be recorded after a booked visit starts and before it ends`() {
    val visit = createVisit()
    val now = LocalDateTime.now()
    val slotStart = now.minusMinutes(30)
    val slot = testSessionSlotRepository.saveAndFlush(
      SessionSlot(sessionTemplateDefault.reference, visit.prisonId, slotStart.toLocalDate(), slotStart, now.plusMinutes(30)),
    )
    visit.sessionSlot = slot
    visit.sessionSlotId = slot.id
    visitEntityHelper.save(visit)

    recordAttendance(visit.reference, conductedAttendance()).expectStatus().isOk

    assertThat(getSavedVisit(visit.reference).visitStatus).isEqualTo(VisitStatus.COMPLETED)
  }

  @ParameterizedTest
  @CsvSource(
    "CONDUCTED,CANCELLATION",
    "CONDUCTED,VISITOR_DID_NOT_ARRIVE",
    "NOT_CONDUCTED,COMPLETED_NORMALLY",
    "NOT_CONDUCTED,BOOKER_CANCELLED",
    "APPROVED,COMPLETED_NORMALLY",
  )
  fun `invalid outcome pairings and substatuses do not complete the visit`(subStatus: VisitSubStatus, outcome: OutcomeStatus) {
    val visit = createVisit()

    recordAttendance(visit.reference, RecordVisitAttendanceDto(subStatus, outcome, staffUsername))
      .expectStatus().isBadRequest

    assertStillBooked(visit)
  }

  @ParameterizedTest
  @ValueSource(booleans = [true, false])
  fun `duplicate and unknown visitors are rejected without changing saved attendance`(duplicate: Boolean) {
    val visit = createVisit(visitorIds = listOf(1))
    val saved = conductedAttendance().copy(visitors = listOf(VisitorAttendanceDto(1, true)))
    recordAttendance(visit.reference, saved).expectStatus().isOk

    val invalidVisitors = if (duplicate) {
      listOf(VisitorAttendanceDto(1, false), VisitorAttendanceDto(1, true))
    } else {
      listOf(VisitorAttendanceDto(1, false), VisitorAttendanceDto(999, true))
    }
    recordAttendance(visit.reference, saved.copy(visitors = invalidVisitors)).expectStatus().isBadRequest

    val savedVisit = getSavedVisit(visit.reference)
    assertThat(savedVisit.visitStatus).isEqualTo(VisitStatus.COMPLETED)
    assertThat(savedVisit.visitors).containsExactly(VisitVisitorDto(1, visitContact = false, attended = true))
  }

  @ParameterizedTest
  @ValueSource(
    strings = [
      """{"actionedBy":"STAFF_USER","outcomeStatus":"COMPLETED_NORMALLY"}""",
      """{"actionedBy":"STAFF_USER","visitSubStatus":"CONDUCTED"}""",
      """{"actionedBy":"STAFF_USER","visitSubStatus":null,"outcomeStatus":"COMPLETED_NORMALLY"}""",
      """{"actionedBy":"STAFF_USER","visitSubStatus":"UNKNOWN","outcomeStatus":"COMPLETED_NORMALLY"}""",
      """{"actionedBy":"STAFF_USER","visitSubStatus":"CONDUCTED","outcomeStatus":"COMPLETED_NORMALLY","actualStartTime":"25:00:00"}""",
      """{"actionedBy":"STAFF_USER","visitSubStatus":"CONDUCTED","outcomeStatus":"COMPLETED_NORMALLY","visitors":[{"nomisPersonId":-1}]}""",
      """{"actionedBy":"STAFF_USER","visitSubStatus":"CONDUCTED","outcomeStatus":"COMPLETED_NORMALLY","search":{"subject":"PRISONER"}}""",
      """{"actionedBy":"STAFF_USER","visitSubStatus":"NOT_CONDUCTED","outcomeStatus":"NOT_RECORDED","search":{"subject":"VISITORS"}}""",
      """{"actionedBy":"STAFF_USER","visitSubStatus":"CONDUCTED","outcomeStatus":"COMPLETED_NORMALLY","search":{"subject":"VISITORS","type":null}}""",
      """{"visitSubStatus":"CONDUCTED","outcomeStatus":"COMPLETED_NORMALLY"}""",
      """{"actionedBy":" ","visitSubStatus":"CONDUCTED","outcomeStatus":"COMPLETED_NORMALLY"}""",
    ],
  )
  fun `invalid request fields return bad request`(body: String) {
    val visit = createVisit()

    callPut(body, webTestClient, VISIT_COMPLETE.replace("{reference}", visit.reference)) {
      roleVisitSchedulerHttpHeaders(it)
      it.contentType = MediaType.APPLICATION_JSON
    }.expectStatus().isBadRequest

    assertStillBooked(visit)
    assertThat(eventAuditRepository.findAllByBookingReference(visit.reference)).isEmpty()
  }

  @Test
  fun `incompatible optional fields and reversed times are rejected`() {
    val visit = createVisit()
    val invalidRequests = listOf(
      conductedAttendance().copy(voRefund = true),
      conductedAttendance().copy(actualStartTime = LocalTime.of(14, 0), actualEndTime = LocalTime.of(13, 0)),
      RecordVisitAttendanceDto(VisitSubStatus.NOT_CONDUCTED, OutcomeStatus.NOT_RECORDED, staffUsername, actualEndTime = LocalTime.of(14, 0)),
    )

    invalidRequests.forEach {
      recordAttendance(visit.reference, it).expectStatus().isBadRequest
      assertStillBooked(visit)
    }
  }

  @Test
  fun `unknown visit returns not found`() {
    recordAttendance("unknown-reference", conductedAttendance()).expectStatus().isNotFound
  }

  @Test
  fun `attendance recording requires authentication and scheduler role`() {
    val visit = createVisit()
    webTestClient.put().uri(VISIT_COMPLETE.replace("{reference}", visit.reference))
      .bodyValue(conductedAttendance()).exchange().expectStatus().isUnauthorized
    recordAttendance(visit.reference, conductedAttendance(), setAuthorisation(roles = listOf("ROLE_OTHER")))
      .expectStatus().isForbidden
    assertStillBooked(visit)
  }

  private fun createVisit(
    status: VisitStatus = VisitStatus.BOOKED,
    subStatus: VisitSubStatus = VisitSubStatus.AUTO_APPROVED,
    visitorIds: List<Long> = emptyList(),
    slotDate: LocalDate = LocalDate.now().minusDays(1),
  ): Visit = visitEntityHelper.create(
    visitStatus = status,
    visitSubStatus = subStatus,
    slotDate = slotDate,
    sessionTemplate = sessionTemplateDefault,
    visitContact = ContactDto("Test contact", null, null),
  ).also { visit ->
    if (visitorIds.isNotEmpty()) {
      visitorIds.forEach { visitEntityHelper.createVisitor(visit, it, false) }
      visitEntityHelper.save(visit)
    }
  }

  private fun conductedAttendance() = RecordVisitAttendanceDto(VisitSubStatus.CONDUCTED, OutcomeStatus.COMPLETED_NORMALLY, staffUsername)

  private fun recordAttendance(
    reference: String,
    attendance: RecordVisitAttendanceDto,
    headers: (HttpHeaders) -> Unit = roleVisitSchedulerHttpHeaders,
  ) = callPut(attendance, webTestClient, VISIT_COMPLETE.replace("{reference}", reference), headers)

  private fun getSavedVisit(reference: String) = getVisitDto(
    callVisitByReference(webTestClient, reference, roleVisitSchedulerHttpHeaders).expectStatus().isOk,
  )

  private fun assertStillBooked(visit: Visit) {
    val savedVisit = getSavedVisit(visit.reference)
    assertThat(savedVisit.visitStatus).isEqualTo(VisitStatus.BOOKED)
    assertThat(savedVisit.visitSubStatus).isEqualTo(visit.visitSubStatus)
    assertThat(savedVisit.outcomeStatus).isNull()
    assertThat(savedVisit.attendanceDetails).isNull()
  }
}
