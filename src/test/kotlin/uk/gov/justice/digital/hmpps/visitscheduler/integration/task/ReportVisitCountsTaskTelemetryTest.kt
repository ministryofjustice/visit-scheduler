package uk.gov.justice.digital.hmpps.visitscheduler.integration.task

import com.microsoft.applicationinsights.TelemetryClient
import org.assertj.core.api.Assertions
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.OutcomeStatus
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VSIPReport
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitRestriction
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitStatus
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitSubStatus
import uk.gov.justice.digital.hmpps.visitscheduler.integration.IntegrationTestBase
import uk.gov.justice.digital.hmpps.visitscheduler.repository.TestSessionTemplateRepository
import uk.gov.justice.digital.hmpps.visitscheduler.task.ReportingTask
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

@Transactional(propagation = Propagation.SUPPORTS)
@DisplayName("Visit Counts Reporting - check events sent")
class ReportVisitCountsTaskTelemetryTest : IntegrationTestBase() {
  @Autowired
  private lateinit var reportingTask: ReportingTask

  @Autowired
  private lateinit var sessionRepository: TestSessionTemplateRepository

  @MockitoSpyBean
  private lateinit var telemetryClient: TelemetryClient

  private val reportDate = LocalDate.now().minusDays(1)

  @BeforeEach
  fun setupData() {
    vsipReportingEntityHelper.create(VSIPReport.VISIT_COUNTS_BY_DAY, reportDate.minusDays(1))
  }

  @Test
  fun `completed-only sessions report visits and listed visitors separately from bookings`() {
    val sessionTemplate = sessionTemplateEntityHelper.create(
      prison = sessionTemplateDefault.prison,
      validFromDate = reportDate.minusWeeks(1),
      dayOfWeek = reportDate.dayOfWeek,
    )
    listOf(
      Triple(VisitRestriction.OPEN, VisitSubStatus.CONDUCTED, 1),
      Triple(VisitRestriction.CLOSED, VisitSubStatus.NOT_CONDUCTED, 2),
    ).forEach { (restriction, subStatus, visitorCount) ->
      val visit = visitEntityHelper.create(
        visitStatus = VisitStatus.COMPLETED,
        visitSubStatus = subStatus,
        visitRestriction = restriction,
        sessionTemplate = sessionTemplate,
        slotDate = reportDate,
      )
      repeat(visitorCount) { visitEntityHelper.createVisitor(visit, it + 1L, false) }
      visitEntityHelper.save(visit)
    }

    val report = reportingTask.getVisitCountsReportByDay().getValue(reportDate)
      .mapNotNull { it.visitCountBySession }.single { it.sessionReference == sessionTemplate.reference }
    Assertions.assertThat(report.openCompletedCount).isEqualTo(1)
    Assertions.assertThat(report.openCompletedVisitorsCount).isEqualTo(1)
    Assertions.assertThat(report.closedCompletedCount).isEqualTo(1)
    Assertions.assertThat(report.closedCompletedVisitorsCount).isEqualTo(2)
    Assertions.assertThat(report.openBookedCount).isZero()
    Assertions.assertThat(report.closedBookedCount).isZero()

    verify(telemetryClient).trackEvent(
      eq("visit-counts-report"),
      org.mockito.kotlin.argThat {
        this["openCompleted"] == "1" &&
          this["openCompletedVisitors"] == "1" &&
          this["closedCompleted"] == "1" &&
          this["closedCompletedVisitors"] == "2"
      },
      isNull(),
    )
  }

  @Test
  fun `when active prisons with no sessions report date and prison details are sent`() {
    // Given
    prisonEntityHelper.create(sessionTemplateDefault.prison.code, activePrison = true, excludeDates = emptyList())

    // When
    val sessionsReport = reportingTask.getVisitCountsReportByDay()[reportDate]!!

    // Then
    Assertions.assertThat(sessionsReport.size).isEqualTo(1)

    verify(telemetryClient, times(1)).trackEvent(eq("visit-counts-report"), any(), isNull())
    assertReportingEventWhenNoSessions(
      reportDate = reportDate.format(DateTimeFormatter.ISO_DATE),
      prisonCode = sessionTemplateDefault.prison.code,
      isBlockedDate = "false",
      hasSessionsOnDate = "false",
    )
  }

  @Test
  fun `when active prisons with sessions report date and prison and session details with visit counts are sent`() {
    // Given

    // Default session template and prison must be removed
    sessionRepository.deleteAll()
    testPrisonRepository.deleteAll()
    testPrisonUserClientRepository.deleteAll()

    val prison1 = prisonEntityHelper.create("ABC", activePrison = true, excludeDates = emptyList())
    val sessionTemplate = sessionTemplateEntityHelper.create(prison = prison1, validFromDate = reportDate.minusMonths(3), weeklyFrequency = 1, dayOfWeek = reportDate.dayOfWeek, startTime = LocalTime.of(11, 0), endTime = LocalTime.of(13, 0), openCapacity = 100, closedCapacity = 35)
    visitEntityHelper.create(prisonCode = prison1.code, visitStatus = VisitStatus.BOOKED, visitRestriction = VisitRestriction.OPEN, sessionTemplate = sessionTemplate, slotDate = reportDate)
    visitEntityHelper.create(prisonCode = prison1.code, visitStatus = VisitStatus.CANCELLED, visitSubStatus = VisitSubStatus.CANCELLED, visitRestriction = VisitRestriction.OPEN, sessionTemplate = sessionTemplate, outcomeStatus = OutcomeStatus.ADMINISTRATIVE_CANCELLATION, slotDate = reportDate)
    visitEntityHelper.create(prisonCode = prison1.code, visitStatus = VisitStatus.BOOKED, visitRestriction = VisitRestriction.CLOSED, sessionTemplate = sessionTemplate, slotDate = reportDate)
    visitEntityHelper.create(prisonCode = prison1.code, visitStatus = VisitStatus.CANCELLED, visitSubStatus = VisitSubStatus.CANCELLED, visitRestriction = VisitRestriction.CLOSED, sessionTemplate = sessionTemplate, outcomeStatus = OutcomeStatus.ADMINISTRATIVE_CANCELLATION, slotDate = reportDate)

    // When
    val sessionsReport = reportingTask.getVisitCountsReportByDay()[reportDate]!!

    // Then
    Assertions.assertThat(sessionsReport.size).isEqualTo(1)

    verify(telemetryClient, times(1)).trackEvent(eq("visit-counts-report"), any(), isNull())
    assertReportingEvent(
      reportDate = reportDate.format(DateTimeFormatter.ISO_DATE),
      prisonCode = sessionTemplate.prison.code,
      isBlockedDate = "false",
      hasSessionsOnDate = "true",
      sessionStart = "11:00:00",
      sessionEnd = "13:00:00",
      openCapacity = "100",
      closedCapacity = "35",
      openBookedCount = "1",
      openBookedVisitorsCount = "0",
      closedBookedCount = "1",
      closedBookedVisitorsCount = "0",
      openCancelledCount = "1",
      closedCancelledCount = "1",
    )
  }

  private fun assertReportingEvent(
    reportDate: String,
    prisonCode: String,
    isBlockedDate: String,
    hasSessionsOnDate: String,
    sessionStart: String,
    sessionEnd: String,
    openCapacity: String,
    closedCapacity: String,
    openBookedCount: String,
    openBookedVisitorsCount: String,
    closedBookedCount: String,
    closedBookedVisitorsCount: String,
    openCancelledCount: String,
    closedCancelledCount: String,
  ) {
    verify(telemetryClient).trackEvent(
      eq("visit-counts-report"),
      org.mockito.kotlin.check { event ->
        Assertions.assertThat(event["reportDate"]).isEqualTo(reportDate)
        Assertions.assertThat(event["prisonCode"]).isEqualTo(prisonCode)
        Assertions.assertThat(event["blockedDate"]).isEqualTo(isBlockedDate)
        Assertions.assertThat(event["hasSessions"]).isEqualTo(hasSessionsOnDate)
        Assertions.assertThat(event["sessionStart"]).isEqualTo(sessionStart)
        Assertions.assertThat(event["sessionEnd"]).isEqualTo(sessionEnd)
        Assertions.assertThat(event["openCapacity"]).isEqualTo(openCapacity)
        Assertions.assertThat(event["closedCapacity"]).isEqualTo(closedCapacity)
        Assertions.assertThat(event["openBooked"]).isEqualTo(openBookedCount)
        Assertions.assertThat(event["openBookedVisitors"]).isEqualTo(openBookedVisitorsCount)
        Assertions.assertThat(event["closedBooked"]).isEqualTo(closedBookedCount)
        Assertions.assertThat(event["closedBookedVisitors"]).isEqualTo(closedBookedVisitorsCount)
        Assertions.assertThat(event["openCancelled"]).isEqualTo(openCancelledCount)
        Assertions.assertThat(event["closedCancelled"]).isEqualTo(closedCancelledCount)
      },
      isNull(),
    )
  }

  private fun assertReportingEventWhenNoSessions(
    reportDate: String,
    prisonCode: String,
    isBlockedDate: String,
    hasSessionsOnDate: String,
  ) {
    verify(telemetryClient).trackEvent(
      eq("visit-counts-report"),
      org.mockito.kotlin.check { event ->
        Assertions.assertThat(event["reportDate"]).isEqualTo(reportDate)
        Assertions.assertThat(event["prisonCode"]).isEqualTo(prisonCode)
        Assertions.assertThat(event["blockedDate"]).isEqualTo(isBlockedDate)
        Assertions.assertThat(event["hasSessions"]).isEqualTo(hasSessionsOnDate)
      },
      isNull(),
    )
  }
}
