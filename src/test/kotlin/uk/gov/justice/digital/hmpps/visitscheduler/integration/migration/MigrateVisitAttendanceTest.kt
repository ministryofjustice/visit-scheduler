package uk.gov.justice.digital.hmpps.visitscheduler.integration.migration

import com.microsoft.applicationinsights.TelemetryClient
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import uk.gov.justice.digital.hmpps.visitscheduler.controller.VISIT_COMPLETE
import uk.gov.justice.digital.hmpps.visitscheduler.dto.ContactDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.MigrateAttendanceDetailsDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.MigrateVisitAttendanceRequestDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.MigrateVisitorAttendanceDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.RecordVisitAttendanceDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.VisitSearchDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.EventAuditType
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.OutcomeStatus
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.UserType
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitSearchSubject
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitSearchType
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitStatus
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitSubStatus
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitType
import uk.gov.justice.digital.hmpps.visitscheduler.helper.callPut
import uk.gov.justice.digital.hmpps.visitscheduler.helper.callVisitByReference
import uk.gov.justice.digital.hmpps.visitscheduler.integration.IntegrationTestBase
import uk.gov.justice.digital.hmpps.visitscheduler.model.entity.Visit
import uk.gov.justice.digital.hmpps.visitscheduler.model.entity.VisitAttendanceDetails
import uk.gov.justice.digital.hmpps.visitscheduler.service.SnsService
import java.time.LocalDate
import java.time.LocalTime

class MigrateVisitAttendanceTest : IntegrationTestBase() {
  private lateinit var migrationHeaders: (HttpHeaders) -> Unit
  private lateinit var visitHeaders: (HttpHeaders) -> Unit

  @MockitoSpyBean
  private lateinit var telemetry: TelemetryClient

  @MockitoSpyBean
  private lateinit var snsService: SnsService

  @BeforeEach
  fun setup() {
    migrationHeaders = setAuthorisation(roles = listOf("ROLE_MIGRATE_VISITS"))
    visitHeaders = setAuthorisation(roles = listOf("ROLE_VISIT_SCHEDULER"))
  }

  @Test
  fun `imports attendance with a system audit and telemetry but no domain event on each submission`() {
    val visit = createVisit()
    val request = request().copy(
      visitors = listOf(MigrateVisitorAttendanceDto(1, true), MigrateVisitorAttendanceDto(2, false)),
      attendanceDetails = MigrateAttendanceDetailsDto(search = VisitSearchDto(VisitSearchSubject.PRISONER, VisitSearchType.FULL_SEARCH)),
    )

    migrate(visit.reference, request).expectStatus().isNoContent
    migrate(visit.reference, request.copy(visitors = request.visitors.reversed())).expectStatus().isNoContent

    val saved = getVisitDto(callVisitByReference(webTestClient, visit.reference, visitHeaders).expectStatus().isOk)
    assertThat(saved.visitStatus).isEqualTo(VisitStatus.COMPLETED)
    assertThat(saved.visitSubStatus).isEqualTo(VisitSubStatus.CONDUCTED)
    assertThat(saved.outcomeStatus).isEqualTo(OutcomeStatus.COMPLETED_NORMALLY)
    assertThat(saved.visitors.associate { it.nomisPersonId to it.attended }).containsEntry(1L, true).containsEntry(2L, false)
    assertThat(saved.attendanceDetails?.search).isEqualTo(request.attendanceDetails?.search)

    val audits = eventAuditRepository.findWithActorByBookingReference(visit.reference)
    assertThat(audits).hasSize(2)
    audits.forEach {
      assertThat(it.type).isEqualTo(EventAuditType.MIGRATED_VISIT_ATTENDANCE)
      assertThat(it.actionedBy.userType).isEqualTo(UserType.SYSTEM)
      assertThat(it.actionedBy.userName).isNull()
    }
    assertThat(eventAuditRepository.findAllByBookingReference(visit.reference).flatMap { it.eventAuditAttributes }).isEmpty()
    verify(telemetry, times(2)).trackEvent(eq("visit-attendance-migrated"), any(), isNull())
    verify(snsService, never()).sendVisitCompletedEvent(any(), any(), any())
  }

  @ParameterizedTest
  @CsvSource("CANCELLED,CANCELLED", "BOOKED,REQUESTED")
  fun `rejects visits that are not eligible`(status: VisitStatus, subStatus: VisitSubStatus) {
    val visit = createVisit(status, subStatus)
    migrate(visit.reference, request()).expectStatus().isBadRequest
    assertThat(getVisitDto(callVisitByReference(webTestClient, visit.reference, visitHeaders).expectStatus().isOk).visitStatus).isEqualTo(status)
    assertThat(eventAuditRepository.findAllByBookingReference(visit.reference)).isEmpty()
  }

  @Test
  fun `rejects future and non social visits`() {
    val future = createVisit(slotDate = LocalDate.now().plusDays(1))
    val video = createVisit(visitType = VisitType.SOCIAL_VIDEO)
    migrate(future.reference, request()).expectStatus().isBadRequest
    migrate(video.reference, request()).expectStatus().isBadRequest
  }

  @Test
  fun `rejects invalid outcomes unknown and duplicate visitors and incomplete searches`() {
    val visit = createVisit()
    val invalid = listOf(
      request().copy(outcomeStatus = OutcomeStatus.VISITOR_DID_NOT_ARRIVE),
      request().copy(visitors = listOf(MigrateVisitorAttendanceDto(3, true))),
      request().copy(visitors = listOf(MigrateVisitorAttendanceDto(1, true), MigrateVisitorAttendanceDto(1, false))),
      request().copy(attendanceDetails = MigrateAttendanceDetailsDto(search = VisitSearchDto(VisitSearchSubject.PRISONER))),
    )
    invalid.forEach { migrate(visit.reference, it).expectStatus().isBadRequest }
    assertThat(eventAuditRepository.findAllByBookingReference(visit.reference)).isEmpty()
  }

  @Test
  fun `later import updates previous attendance`() {
    val visit = createVisit()
    val imported = request().copy(
      visitors = listOf(MigrateVisitorAttendanceDto(1, true)),
      attendanceDetails = MigrateAttendanceDetailsDto(search = VisitSearchDto(VisitSearchSubject.PRISONER, VisitSearchType.FULL_SEARCH)),
    )
    migrate(visit.reference, imported).expectStatus().isNoContent
    val update = request().copy(
      outcomeStatus = OutcomeStatus.TERMINATED_BY_STAFF,
      visitors = listOf(MigrateVisitorAttendanceDto(1, false)),
      attendanceDetails = MigrateAttendanceDetailsDto(search = VisitSearchDto(VisitSearchSubject.PRISONER, VisitSearchType.RUBDOWN_LEVEL_A)),
    )
    migrate(visit.reference, update).expectStatus().isNoContent
    val saved = getVisitDto(callVisitByReference(webTestClient, visit.reference, visitHeaders).expectStatus().isOk)
    assertThat(saved.outcomeStatus).isEqualTo(OutcomeStatus.TERMINATED_BY_STAFF)
    assertThat(saved.visitors.associate { it.nomisPersonId to it.attended }).containsEntry(1L, false)
    assertThat(saved.attendanceDetails?.search).isEqualTo(update.attendanceDetails?.search)
    assertThat(eventAuditRepository.findAllByBookingReference(visit.reference)).hasSize(2)
  }

  @Test
  fun `omitted visitor and search clear existing data`() {
    listOf(null, MigrateAttendanceDetailsDto()).forEach { details ->
      val visit = createVisit(withExistingAttendance = true)

      migrate(visit.reference, request().copy(visitors = listOf(MigrateVisitorAttendanceDto(1, false)), attendanceDetails = details)).expectStatus().isNoContent

      val saved = getVisitDto(callVisitByReference(webTestClient, visit.reference, visitHeaders).expectStatus().isOk)
      assertThat(saved.visitors.associate { it.nomisPersonId to it.attended }).containsEntry(1L, false).containsEntry(2L, null)
      assertThat(saved.attendanceDetails).isNull()
    }
  }

  @Test
  fun `omitted or empty visitors clear all existing attendance`() {
    listOf(
      """{"nomisVisitId":123,"visitSubStatus":"CONDUCTED","outcomeStatus":"COMPLETED_NORMALLY"}""",
      """{"nomisVisitId":123,"visitSubStatus":"CONDUCTED","outcomeStatus":"COMPLETED_NORMALLY","visitors":[]}""",
    ).forEach { body ->
      val visit = createVisit(withExistingAttendance = true)
      webTestClient.put().uri("/migrate-visits/${visit.reference}/complete")
        .headers(migrationHeaders).contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange()
        .expectStatus().isNoContent
      val saved = getVisitDto(callVisitByReference(webTestClient, visit.reference, visitHeaders).expectStatus().isOk)
      assertThat(saved.visitors.associate { it.nomisPersonId to it.attended }).containsEntry(1L, null).containsEntry(2L, null)
    }
  }

  @Test
  fun `null or omitted visitor attendance clears recorded attendance`() {
    val visit = createVisit(withExistingAttendance = true)
    listOf(
      """{"nomisVisitId":123,"visitSubStatus":"CONDUCTED","outcomeStatus":"COMPLETED_NORMALLY","visitors":[{"nomisPersonId":2,"attended":null}]}""",
      """{"nomisVisitId":123,"visitSubStatus":"CONDUCTED","outcomeStatus":"COMPLETED_NORMALLY","visitors":[{"nomisPersonId":2}]}""",
    ).forEach { body ->
      migrate(visit.reference, request().copy(visitors = listOf(MigrateVisitorAttendanceDto(2, true)))).expectStatus().isNoContent
      webTestClient.put().uri("/migrate-visits/${visit.reference}/complete")
        .headers(migrationHeaders).contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange()
        .expectStatus().isNoContent
      val saved = getVisitDto(callVisitByReference(webTestClient, visit.reference, visitHeaders).expectStatus().isOk)
      assertThat(saved.visitors.associate { it.nomisPersonId to it.attended }).containsEntry(2L, null)
    }
  }

  @Test
  fun `import can overwrite a subsequent staff update`() {
    val visit = createVisit()
    migrate(visit.reference, request()).expectStatus().isNoContent
    val staffUpdate = RecordVisitAttendanceDto(VisitSubStatus.NOT_CONDUCTED, OutcomeStatus.NOT_RECORDED, "STAFF_USER")
    callPut(staffUpdate, webTestClient, VISIT_COMPLETE.replace("{reference}", visit.reference), visitHeaders).expectStatus().isOk

    migrate(visit.reference, request()).expectStatus().isNoContent

    val saved = getVisitDto(callVisitByReference(webTestClient, visit.reference, visitHeaders).expectStatus().isOk)
    assertThat(saved.visitSubStatus).isEqualTo(VisitSubStatus.CONDUCTED)
    assertThat(saved.outcomeStatus).isEqualTo(OutcomeStatus.COMPLETED_NORMALLY)
    assertThat(eventAuditRepository.findAllByBookingReference(visit.reference)).hasSize(3)
  }

  @Test
  fun `not conducted update preserves previously recorded actual times`() {
    val visit = createVisit()
    val conducted = RecordVisitAttendanceDto(
      VisitSubStatus.CONDUCTED,
      OutcomeStatus.COMPLETED_NORMALLY,
      "STAFF_USER",
      actualStartTime = LocalTime.NOON,
      actualEndTime = LocalTime.of(13, 0),
    )
    callPut(conducted, webTestClient, VISIT_COMPLETE.replace("{reference}", visit.reference), visitHeaders).expectStatus().isOk
    val notConducted = request().copy(visitSubStatus = VisitSubStatus.NOT_CONDUCTED, outcomeStatus = OutcomeStatus.NOT_RECORDED)

    migrate(visit.reference, notConducted).expectStatus().isNoContent

    val saved = getVisitDto(callVisitByReference(webTestClient, visit.reference, visitHeaders).expectStatus().isOk)
    assertThat(saved.visitSubStatus).isEqualTo(VisitSubStatus.NOT_CONDUCTED)
    assertThat(saved.attendanceDetails?.actualStartTime).isEqualTo(LocalTime.NOON)
    assertThat(saved.attendanceDetails?.actualEndTime).isEqualTo(LocalTime.of(13, 0))
  }

  @Test
  fun `migration preserves an existing visiting order refund decision`() {
    val visit = createVisit()
    val staffAttendance = RecordVisitAttendanceDto(
      VisitSubStatus.NOT_CONDUCTED,
      OutcomeStatus.NOT_RECORDED,
      "STAFF_USER",
      voRefund = true,
    )
    callPut(staffAttendance, webTestClient, VISIT_COMPLETE.replace("{reference}", visit.reference), visitHeaders).expectStatus().isOk

    migrate(visit.reference, request()).expectStatus().isNoContent

    val saved = getVisitDto(callVisitByReference(webTestClient, visit.reference, visitHeaders).expectStatus().isOk)
    assertThat(saved.attendanceDetails?.voRefund).isTrue()
  }

  @Test
  fun `migration cannot set actual times and preserves times recorded by staff`() {
    val newVisit = createVisit()
    val body = """{"nomisVisitId":123,"visitSubStatus":"CONDUCTED","outcomeStatus":"COMPLETED_NORMALLY","attendanceDetails":{"actualStartTime":"14:00:00","actualEndTime":"15:00:00"}}"""
    webTestClient.put().uri("/migrate-visits/${newVisit.reference}/complete")
      .headers(migrationHeaders).contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange()
      .expectStatus().isNoContent
    val newSaved = getVisitDto(callVisitByReference(webTestClient, newVisit.reference, visitHeaders).expectStatus().isOk)
    assertThat(newSaved.attendanceDetails).isNull()

    val visit = createVisit()
    val staffAttendance = RecordVisitAttendanceDto(
      VisitSubStatus.CONDUCTED,
      OutcomeStatus.COMPLETED_NORMALLY,
      "STAFF_USER",
      search = VisitSearchDto(VisitSearchSubject.PRISONER, VisitSearchType.FULL_SEARCH),
      actualStartTime = LocalTime.NOON,
      actualEndTime = LocalTime.of(13, 0),
    )
    callPut(staffAttendance, webTestClient, VISIT_COMPLETE.replace("{reference}", visit.reference), visitHeaders).expectStatus().isOk
    webTestClient.put().uri("/migrate-visits/${visit.reference}/complete")
      .headers(migrationHeaders).contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange()
      .expectStatus().isNoContent

    val saved = getVisitDto(callVisitByReference(webTestClient, visit.reference, visitHeaders).expectStatus().isOk)
    assertThat(saved.attendanceDetails?.actualStartTime).isEqualTo(LocalTime.NOON)
    assertThat(saved.attendanceDetails?.actualEndTime).isEqualTo(LocalTime.of(13, 0))
    assertThat(saved.attendanceDetails?.search).isNull()
    assertThat(eventAuditRepository.findAllByBookingReference(visit.reference)).hasSize(2)
  }

  @Test
  fun `existing actual times are not validated as migrated attendance`() {
    val visit = createVisit(withInvalidActualTimes = true)

    migrate(visit.reference, request()).expectStatus().isNoContent

    val saved = getVisitDto(callVisitByReference(webTestClient, visit.reference, visitHeaders).expectStatus().isOk)
    assertThat(saved.attendanceDetails?.actualStartTime).isEqualTo(LocalTime.of(14, 0))
    assertThat(saved.attendanceDetails?.actualEndTime).isEqualTo(LocalTime.of(13, 0))
  }

  @Test
  fun `not conducted can import visitor flags and missing visit and wrong role fail`() {
    val visit = createVisit()
    val notConducted = request().copy(
      visitSubStatus = VisitSubStatus.NOT_CONDUCTED,
      outcomeStatus = OutcomeStatus.VISITOR_DECLINED_ENTRY,
      visitors = listOf(MigrateVisitorAttendanceDto(1, false)),
    )
    migrate(visit.reference, notConducted, setAuthorisation(roles = listOf("ROLE_OTHER"))).expectStatus().isForbidden
    migrate("missing-reference", notConducted).expectStatus().isNotFound
    migrate(visit.reference, notConducted).expectStatus().isNoContent
    val saved = getVisitDto(callVisitByReference(webTestClient, visit.reference, visitHeaders).expectStatus().isOk)
    assertThat(saved.visitSubStatus).isEqualTo(VisitSubStatus.NOT_CONDUCTED)
    assertThat(saved.visitors.associate { it.nomisPersonId to it.attended }).containsEntry(1L, false).containsEntry(2L, null)
  }

  private fun createVisit(
    status: VisitStatus = VisitStatus.BOOKED,
    subStatus: VisitSubStatus = VisitSubStatus.AUTO_APPROVED,
    slotDate: LocalDate = LocalDate.now().minusDays(1),
    visitType: VisitType = VisitType.SOCIAL,
    withExistingAttendance: Boolean = false,
    withInvalidActualTimes: Boolean = false,
  ): Visit = visitEntityHelper.create(
    visitStatus = status,
    visitSubStatus = subStatus,
    slotDate = slotDate,
    sessionTemplate = sessionTemplateDefault,
    visitContact = ContactDto("Test contact", null, null),
    visitType = visitType,
  ).also {
    visitEntityHelper.createVisitor(it, 1, false)
    visitEntityHelper.createVisitor(it, 2, false)
    if (withExistingAttendance) it.visitors.single { visitor -> visitor.nomisPersonId == 2L }.attended = true
    if (withExistingAttendance || withInvalidActualTimes) {
      it.attendanceDetails = VisitAttendanceDetails(
        visitId = it.id,
        visit = it,
        searchSubject = VisitSearchSubject.PRISONER.takeIf { withExistingAttendance },
        searchType = VisitSearchType.RUBDOWN_LEVEL_A.takeIf { withExistingAttendance },
        actualStartTime = LocalTime.of(14, 0).takeIf { withInvalidActualTimes },
        actualEndTime = LocalTime.of(13, 0).takeIf { withInvalidActualTimes },
      )
    }
    visitEntityHelper.save(it)
  }

  private fun request() = MigrateVisitAttendanceRequestDto(123456, VisitSubStatus.CONDUCTED, OutcomeStatus.COMPLETED_NORMALLY)

  private fun migrate(reference: String, request: MigrateVisitAttendanceRequestDto, headers: (HttpHeaders) -> Unit = migrationHeaders) = callPut(request, webTestClient, "/migrate-visits/$reference/complete", headers)
}
