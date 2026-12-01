package uk.gov.justice.digital.hmpps.visitscheduler.integration.visit

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus.UNPROCESSABLE_CONTENT
import org.springframework.test.web.reactive.server.WebTestClient
import org.springframework.transaction.annotation.Propagation.SUPPORTS
import org.springframework.transaction.annotation.Transactional
import uk.gov.justice.digital.hmpps.visitscheduler.config.ApplicationValidationErrorResponse
import uk.gov.justice.digital.hmpps.visitscheduler.controller.VISIT_BOOK
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.ApplicationStatus.IN_PROGRESS
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.ApplicationValidationErrorCodes.APPLICATION_INVALID_NON_ASSOCIATION_VISITS
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.ApplicationValidationErrorCodes.APPLICATION_INVALID_NO_SLOT_CAPACITY
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.ApplicationValidationErrorCodes.APPLICATION_INVALID_NO_VO_BALANCE
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.ApplicationValidationErrorCodes.APPLICATION_INVALID_PRISON_PRISONER_MISMATCH
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.ApplicationValidationErrorCodes.APPLICATION_INVALID_REMAND_VISIT_LIMIT_FOR_WEEK_REACHED
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.ApplicationValidationErrorCodes.APPLICATION_INVALID_SESSION_DATE_BLOCKED
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.ApplicationValidationErrorCodes.APPLICATION_INVALID_SESSION_NOT_AVAILABLE
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.ApplicationValidationErrorCodes.APPLICATION_INVALID_VISIT_ALREADY_BOOKED
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.ApplicationValidationErrorCodes.APPLICATION_INVALID_VISIT_DATE_BLOCKED
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.IncentiveLevel
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.PrisonerCategoryType
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.SessionTemplateVisitOrderRestrictionType
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.SessionTemplateVisitOrderRestrictionType.NONE
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.UserType
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitRestriction
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitStatus
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitSubStatus
import uk.gov.justice.digital.hmpps.visitscheduler.dto.prison.api.VisitBalancesDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.prisonersearch.PrisonerSearchResultDto
import uk.gov.justice.digital.hmpps.visitscheduler.helper.AllowedSessionLocationHierarchy
import uk.gov.justice.digital.hmpps.visitscheduler.helper.SessionSlotEntityHelper
import uk.gov.justice.digital.hmpps.visitscheduler.helper.callAddPrisonExcludeDate
import uk.gov.justice.digital.hmpps.visitscheduler.helper.callAddSessionTemplateExcludeDate
import uk.gov.justice.digital.hmpps.visitscheduler.helper.callVisitBook
import uk.gov.justice.digital.hmpps.visitscheduler.integration.IntegrationTestBase
import uk.gov.justice.digital.hmpps.visitscheduler.model.entity.Visit
import uk.gov.justice.digital.hmpps.visitscheduler.model.entity.application.Application
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters

@Transactional(propagation = SUPPORTS)
@DisplayName("test validations on PUT $VISIT_BOOK API call.")
class BookVisitValidationTest : IntegrationTestBase() {

  private lateinit var roleVisitSchedulerHttpHeaders: (HttpHeaders) -> Unit

  private lateinit var reservedPublicApplication: Application
  private lateinit var reservedStaffApplication: Application

  private final val prisonerId = "ABC123QQ"
  private final val remandPrisonerId = "DEF123WW"
  private final val prisonCode = "ABC"
  private final val remandPrisonCode = "ZZZ"

  @Autowired
  private lateinit var sessionSlotEntityHelper: SessionSlotEntityHelper

  @BeforeEach
  internal fun setUp() {
    roleVisitSchedulerHttpHeaders = setAuthorisation(roles = listOf("ROLE_VISIT_SCHEDULER"))

    reservedPublicApplication = applicationEntityHelper.create(
      prisonerId = prisonerId,
      prisonCode = prisonCode,
      sessionTemplate = sessionTemplateDefault,
      applicationStatus = IN_PROGRESS,
      userType = UserType.PUBLIC,
    )

    applicationEntityHelper.createContact(application = reservedPublicApplication, name = "Jane Doe", phone = "01234 098765", email = "email@example.com")
    applicationEntityHelper.createVisitor(application = reservedPublicApplication, nomisPersonId = 321L, visitContact = true)
    applicationEntityHelper.createSupport(application = reservedPublicApplication, description = "Some Text")
    reservedPublicApplication = applicationEntityHelper.save(reservedPublicApplication)

    reservedStaffApplication = applicationEntityHelper.create(
      prisonerId = prisonerId,
      prisonCode = prisonCode,
      sessionTemplate = sessionTemplateDefault,
      applicationStatus = IN_PROGRESS,
      userType = UserType.STAFF,
    )

    applicationEntityHelper.createContact(application = reservedStaffApplication, name = "Jane Doe", phone = "01234 098765", email = "email@example.com")
    applicationEntityHelper.createVisitor(application = reservedStaffApplication, nomisPersonId = 321L, visitContact = true)
    applicationEntityHelper.createSupport(application = reservedStaffApplication, description = "Some Text")
    reservedStaffApplication = applicationEntityHelper.save(reservedStaffApplication)
  }

  @Test
  fun `when public application does not match prisoner prison code an exception is thrown`() {
    // Given
    val applicationReference = reservedPublicApplication.reference
    // application's prison code is different to prisoner's prison code
    val prisonerDto = PrisonerSearchResultDto(prisonerNumber = prisonerId, "john", "smith", prisonId = "SWI")
    prisonOffenderSearchMockServer.stubGetPrisoner(prisonerId, prisonerDto)

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, applicationReference)

    // Then

    responseSpec
      .expectStatus().isEqualTo(UNPROCESSABLE_CONTENT.value())

    val validationErrorResponse = getValidationErrorResponse(responseSpec)
    assertThat(validationErrorResponse.validationErrors.size).isEqualTo(1)
    assertThat(validationErrorResponse.validationErrors).contains(APPLICATION_INVALID_PRISON_PRISONER_MISMATCH)
  }

  @Test
  fun `when public application matches prisoner prison code visit is booked successfully`() {
    // Given
    val applicationReference = reservedPublicApplication.reference
    // application's prison code is different to prisoner's prison code
    val prisonerDto = PrisonerSearchResultDto(prisonerNumber = prisonerId, "john", "smith", prisonId = reservedPublicApplication.prison.code)
    prisonOffenderSearchMockServer.stubGetPrisoner(prisonerId, prisonerDto)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(prisonerId, VisitBalancesDto(remainingVo = 5, remainingPvo = 5))

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, applicationReference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when public application is not eligible for session due to incentive mismatch an exception is thrown`() {
    // Given
    // prisoner has incentive level as STANDARD
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode, IncentiveLevel.STANDARD)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(prisonerId, VisitBalancesDto(remainingVo = 5, remainingPvo = 5))

    // session is available for Enhanced scope
    val sessionTemplate = sessionTemplateEntityHelper.create(
      permittedIncentiveLevels = mutableListOf(sessionPrisonerIncentiveLevelHelper.create("Enhanced", prisonCode, incentiveLevelList = listOf(IncentiveLevel.ENHANCED))),
    )

    // application has been created with session for ENHANCED scope
    val application = applicationEntityHelper.create(
      prisonerId = prisonerId,
      prisonCode = prisonCode,
      sessionTemplate = sessionTemplate,
      applicationStatus = IN_PROGRESS,
      userType = UserType.PUBLIC,
    )

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, application.reference)

    // Then
    responseSpec.expectStatus().isEqualTo(UNPROCESSABLE_CONTENT.value())

    val validationErrorResponse = getValidationErrorResponse(responseSpec)
    assertThat(validationErrorResponse.validationErrors.size).isEqualTo(1)
    assertThat(validationErrorResponse.validationErrors).contains(APPLICATION_INVALID_SESSION_NOT_AVAILABLE)
  }

  @Test
  fun `when prisoner incentive level matches session visit is booked successfully`() {
    // Given
    // prisoner has incentive level as STANDARD
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode, IncentiveLevel.STANDARD)

    // session is available for STANDARD scope
    val sessionTemplate = sessionTemplateEntityHelper.create(
      permittedIncentiveLevels = mutableListOf(sessionPrisonerIncentiveLevelHelper.create("STANDARD", prisonCode, incentiveLevelList = listOf(IncentiveLevel.STANDARD))),
    )

    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(prisonerId, VisitBalancesDto(remainingVo = 5, remainingPvo = 5))

    // application has been created with session for STANDARD scope
    val application = applicationEntityHelper.create(
      prisonerId = prisonerId,
      prisonCode = prisonCode,
      sessionTemplate = sessionTemplate,
      applicationStatus = IN_PROGRESS,
      userType = UserType.PUBLIC,
    )
    applicationEntityHelper.createContact(application = application, name = "Jane Doe", phone = "01234 098765", email = "email@example.com")
    applicationEntityHelper.createVisitor(application = application, nomisPersonId = 321L, visitContact = true)
    applicationEntityHelper.save(application)
    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, application.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when public application is not eligible for session due to category mismatch an exception is thrown`() {
    // Given
    // prisoner has category B
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode, category = PrisonerCategoryType.B.code)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(prisonerId, VisitBalancesDto(remainingVo = 5, remainingPvo = 5))

    // session is available for Category C
    val sessionTemplate = sessionTemplateEntityHelper.create(
      permittedCategories = mutableListOf(sessionPrisonerCategoryHelper.create("Enhanced", prisonCode, prisonerCategories = listOf(PrisonerCategoryType.C))),
    )

    // application has been created with session for ENHANCED scope
    val application = applicationEntityHelper.create(
      prisonerId = prisonerId,
      prisonCode = prisonCode,
      sessionTemplate = sessionTemplate,
      applicationStatus = IN_PROGRESS,
      userType = UserType.PUBLIC,
    )

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, application.reference)

    // Then
    responseSpec
      .expectStatus().isEqualTo(UNPROCESSABLE_CONTENT.value())

    val validationErrorResponse = getValidationErrorResponse(responseSpec)
    assertThat(validationErrorResponse.validationErrors.size).isEqualTo(1)
    assertThat(validationErrorResponse.validationErrors).contains(APPLICATION_INVALID_SESSION_NOT_AVAILABLE)
  }

  @Test
  fun `when prisoner category matches session visit is booked successfully`() {
    // Given
    // prisoner has category as B
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode, category = PrisonerCategoryType.B.code)

    // session is available for Category B
    val sessionTemplate = sessionTemplateEntityHelper.create(
      permittedCategories = mutableListOf(sessionPrisonerCategoryHelper.create("CatB", prisonCode, prisonerCategories = listOf(PrisonerCategoryType.B))),
    )

    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(prisonerId, VisitBalancesDto(remainingVo = 5, remainingPvo = 5))

    // application has been created with session for STANDARD scope
    val application = applicationEntityHelper.create(
      prisonerId = prisonerId,
      prisonCode = prisonCode,
      sessionTemplate = sessionTemplate,
      applicationStatus = IN_PROGRESS,
      userType = UserType.PUBLIC,
    )
    applicationEntityHelper.createContact(application = application, name = "Jane Doe", phone = "01234 098765", email = "email@example.com")
    applicationEntityHelper.createVisitor(application = application, nomisPersonId = 321L, visitContact = true)
    applicationEntityHelper.save(application)
    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, application.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when public application is not eligible for session due to location mismatch an exception is thrown`() {
    // Given
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)

    // session is available for location B
    val sessionTemplate = sessionTemplateEntityHelper.create(
      permittedLocationGroups = mutableListOf(
        sessionLocationGroupHelper.create("Enhanced", prisonCode, listOf(AllowedSessionLocationHierarchy(levelOneCode = "B"))),
      ),
    )

    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    // prisoner is in location C
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(prisonerId, VisitBalancesDto(remainingVo = 5, remainingPvo = 5))

    // application has been created with session for location B
    val application = applicationEntityHelper.create(
      prisonerId = prisonerId,
      prisonCode = prisonCode,
      sessionTemplate = sessionTemplate,
      applicationStatus = IN_PROGRESS,
      userType = UserType.PUBLIC,
    )

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, application.reference)

    // Then
    responseSpec
      .expectStatus().isEqualTo(UNPROCESSABLE_CONTENT.value())

    val validationErrorResponse = getValidationErrorResponse(responseSpec)
    assertThat(validationErrorResponse.validationErrors.size).isEqualTo(1)
    assertThat(validationErrorResponse.validationErrors).contains(APPLICATION_INVALID_SESSION_NOT_AVAILABLE)
  }

  @Test
  fun `when public application location matches session template location visit is booked successfully`() {
    // Given
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    // prisoner is in location C
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(prisonerId, VisitBalancesDto(remainingVo = 5, remainingPvo = 5))

    // session is available for location C
    val sessionTemplate = sessionTemplateEntityHelper.create(
      permittedLocationGroups = mutableListOf(
        sessionLocationGroupHelper.create("location", prisonCode, listOf(AllowedSessionLocationHierarchy(levelOneCode = "C"))),
      ),
    )

    // application has been created with session for location C
    val application = applicationEntityHelper.create(
      prisonerId = prisonerId,
      prisonCode = prisonCode,
      sessionTemplate = sessionTemplate,
      applicationStatus = IN_PROGRESS,
      userType = UserType.PUBLIC,
    )
    applicationEntityHelper.createContact(application = application, name = "Jane Doe", phone = "01234 098765", email = "email@example.com")
    applicationEntityHelper.createVisitor(application = application, nomisPersonId = 321L, visitContact = true)
    applicationEntityHelper.save(application)

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, application.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when public application clashes with existing non association visits an exception is thrown`() {
    // Given
    val nonAssociationPrisonerId = "SS11ABC"
    val visitBalance = VisitBalancesDto(remainingVo = 5, remainingPvo = 5)
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociation(prisonerId, nonAssociationPrisonerId)
    prisonApiMockServer.stubGetVisitBalances(prisonerId, visitBalance)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")

    // visit for non-association has been added on the same date as reserved application
    visitEntityHelper.create(
      sessionTemplate = sessionTemplateDefault,
      prisonerId = nonAssociationPrisonerId,
      slotDate = reservedPublicApplication.sessionSlot.slotDate,
      visitStatus = VisitStatus.BOOKED,
      prisonCode = reservedPublicApplication.prison.code,
    )

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, reservedPublicApplication.reference)

    // Then
    responseSpec
      .expectStatus().isEqualTo(UNPROCESSABLE_CONTENT.value())

    val validationErrorResponse = getValidationErrorResponse(responseSpec)
    assertThat(validationErrorResponse.validationErrors.size).isEqualTo(1)
    assertThat(validationErrorResponse.validationErrors).contains(APPLICATION_INVALID_NON_ASSOCIATION_VISITS)
  }

  @Test
  fun `when staff application clashes with existing non association visits an exception is thrown`() {
    // Given
    val nonAssociationPrisonerId = "SS11ABC"
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociation(prisonerId, nonAssociationPrisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")

    // visit for non-association has been added on the same date as reserved application
    visitEntityHelper.create(
      sessionTemplate = sessionTemplateDefault,
      prisonerId = nonAssociationPrisonerId,
      slotDate = reservedStaffApplication.sessionSlot.slotDate,
      visitStatus = VisitStatus.BOOKED,
      prisonCode = reservedStaffApplication.prison.code,
    )

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, reservedStaffApplication.reference)

    // Then
    responseSpec
      .expectStatus().isEqualTo(UNPROCESSABLE_CONTENT.value())

    val validationErrorResponse = getValidationErrorResponse(responseSpec)
    assertThat(validationErrorResponse.validationErrors.size).isEqualTo(1)
    assertThat(validationErrorResponse.validationErrors).contains(APPLICATION_INVALID_NON_ASSOCIATION_VISITS)
  }

  @Test
  fun `when public application clashes with existing non association application that is not booked then visit is booked successfully`() {
    // Given
    val nonAssociationPrisonerId = "SS11ABC"
    val visitBalance = VisitBalancesDto(remainingVo = 5, remainingPvo = 5)
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociation(prisonerId, nonAssociationPrisonerId)
    prisonApiMockServer.stubGetVisitBalances(prisonerId, visitBalance)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")

    // application for non-association has been added on the same date
    applicationEntityHelper.create(
      prisonerId = nonAssociationPrisonerId,
      prisonCode = prisonCode,
      sessionTemplate = sessionTemplateDefault,
      applicationStatus = IN_PROGRESS,
      userType = UserType.PUBLIC,
    )

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, reservedPublicApplication.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when staff application clashes with existing non association application that is not booked then visit is booked successfully`() {
    // Given
    val nonAssociationPrisonerId = "SS11ABC"
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociation(prisonerId, nonAssociationPrisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")

    // application for non-association has been added on the same date
    applicationEntityHelper.create(
      prisonerId = nonAssociationPrisonerId,
      prisonCode = prisonCode,
      sessionTemplate = sessionTemplateDefault,
      applicationStatus = IN_PROGRESS,
      userType = UserType.STAFF,
    )

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, reservedStaffApplication.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when non association visit is for a different prison a public visit is booked successfully`() {
    // Given
    val nonAssociationPrisonerId = "SS11ABC"
    val visitBalance = VisitBalancesDto(remainingVo = 5, remainingPvo = 5)
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociation(prisonerId, nonAssociationPrisonerId)
    prisonApiMockServer.stubGetVisitBalances(prisonerId, visitBalance)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")

    // visit for non-association has been added on the same date but is for a different prison
    visitEntityHelper.create(
      sessionTemplate = sessionTemplateDefault,
      prisonerId = nonAssociationPrisonerId,
      slotDate = reservedPublicApplication.sessionSlot.slotDate,
      visitStatus = VisitStatus.BOOKED,
      prisonCode = "TST",
    )

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, reservedPublicApplication.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when non association visit is for a different prison a staff visit is booked successfully`() {
    // Given
    val nonAssociationPrisonerId = "SS11ABC"
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociation(prisonerId, nonAssociationPrisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")

    // visit for non-association has been added on the same date but is for a different prison
    visitEntityHelper.create(
      sessionTemplate = sessionTemplateDefault,
      prisonerId = nonAssociationPrisonerId,
      slotDate = reservedStaffApplication.sessionSlot.slotDate,
      visitStatus = VisitStatus.BOOKED,
      prisonCode = "TST",
    )

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, reservedStaffApplication.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when public application is being booked on an already booked visit on same session for same prisoner an exception is thrown`() {
    // Given
    val visitBalance = VisitBalancesDto(remainingVo = 5, remainingPvo = 5)
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetVisitBalances(prisonerId, visitBalance)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")

    // visit for prisoner has already been booked on same session
    visitEntityHelper.create(
      sessionTemplate = sessionTemplateDefault,
      prisonerId = prisonerId,
      slotDate = reservedPublicApplication.sessionSlot.slotDate,
      visitStatus = VisitStatus.BOOKED,
      prisonCode = reservedPublicApplication.prison.code,
    )

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, reservedPublicApplication.reference)

    // Then
    val validationErrorResponse = getValidationErrorResponse(responseSpec)
    assertThat(validationErrorResponse.validationErrors.size).isEqualTo(1)
    assertThat(validationErrorResponse.validationErrors).contains(APPLICATION_INVALID_VISIT_ALREADY_BOOKED)
  }

  @Test
  fun `when staff application is being booked on an already booked visit on same session for same prisoner an exception is thrown`() {
    // Given
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")

    // visit for prisoner has already been booked on same session
    visitEntityHelper.create(
      sessionTemplate = sessionTemplateDefault,
      prisonerId = prisonerId,
      slotDate = reservedStaffApplication.sessionSlot.slotDate,
      visitStatus = VisitStatus.BOOKED,
      prisonCode = reservedStaffApplication.prison.code,
    )

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, reservedStaffApplication.reference)

    // Then
    val validationErrorResponse = getValidationErrorResponse(responseSpec)
    assertThat(validationErrorResponse.validationErrors.size).isEqualTo(1)
    assertThat(validationErrorResponse.validationErrors).contains(APPLICATION_INVALID_VISIT_ALREADY_BOOKED)
  }

  @Test
  fun `when public application is being booked on a cancelled visit on same session for same prisoner visit is booked successfully`() {
    // Given
    val visitBalance = VisitBalancesDto(remainingVo = 5, remainingPvo = 5)
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetVisitBalances(prisonerId, visitBalance)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")

    // visit for prisoner on same session has been cancelled
    visitEntityHelper.create(
      sessionTemplate = sessionTemplateDefault,
      prisonerId = prisonerId,
      slotDate = reservedPublicApplication.sessionSlot.slotDate,
      visitStatus = VisitStatus.CANCELLED,
      visitSubStatus = VisitSubStatus.CANCELLED,
      prisonCode = reservedPublicApplication.prison.code,
    )

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, reservedPublicApplication.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when staff application is being booked on a cancelled visit on same session for same prisoner visit is booked successfully`() {
    // Given
    val visitBalance = VisitBalancesDto(remainingVo = 5, remainingPvo = 5)
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetVisitBalances(prisonerId, visitBalance)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")

    // visit for prisoner on same session has been cancelled
    visitEntityHelper.create(
      sessionTemplate = sessionTemplateDefault,
      prisonerId = prisonerId,
      slotDate = reservedStaffApplication.sessionSlot.slotDate,
      visitStatus = VisitStatus.CANCELLED,
      visitSubStatus = VisitSubStatus.CANCELLED,
      prisonCode = reservedStaffApplication.prison.code,
    )

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, reservedStaffApplication.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when public application is being booked on an application on same session for same prisoner visit is booked successfully`() {
    // Given
    val visitBalance = VisitBalancesDto(remainingVo = 5, remainingPvo = 5)
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetVisitBalances(prisonerId, visitBalance)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")

    // application for same prisoner already exists
    applicationEntityHelper.create(
      prisonerId = prisonerId,
      prisonCode = prisonCode,
      sessionTemplate = sessionTemplateDefault,
      applicationStatus = IN_PROGRESS,
      userType = UserType.PUBLIC,
    )

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, reservedPublicApplication.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when staff application is being booked on an application on same session for same prisoner visit is booked successfully`() {
    // Given
    val visitBalance = VisitBalancesDto(remainingVo = 5, remainingPvo = 5)
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetVisitBalances(prisonerId, visitBalance)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")

    // application for same prisoner already exists
    applicationEntityHelper.create(
      prisonerId = prisonerId,
      prisonCode = prisonCode,
      sessionTemplate = sessionTemplateDefault,
      applicationStatus = IN_PROGRESS,
      userType = UserType.STAFF,
    )

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, reservedStaffApplication.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when application is being updated for the same date the prisoner visit is booked successfully`() {
    // Given
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")

    // visit for prisoner already exists
    var visit = visitEntityHelper.create(
      sessionTemplate = sessionTemplateDefault,
      prisonerId = prisonerId,
      slotDate = startDate,
      visitStatus = VisitStatus.BOOKED,
    )
    visitEntityHelper.createContact(visit = visit, name = "Jane Doe", phone = "01234 098765")
    visit = visitEntityHelper.save(visit)

    var updateVisitApplication = applicationEntityHelper.create(visit)
    updateVisitApplication.applicationStatus = IN_PROGRESS
    updateVisitApplication.visitId = visit.id

    // change to only add a visitor
    applicationEntityHelper.createVisitor(application = updateVisitApplication, nomisPersonId = 331L, visitContact = false)
    updateVisitApplication = applicationEntityHelper.save(updateVisitApplication)

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, updateVisitApplication.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when application is being updated to a date where prisoners visit exist an exception is thrown`() {
    // Given
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")

    // 2 visits for prisoner already exists
    var visit1 = visitEntityHelper.create(
      sessionTemplate = sessionTemplateDefault,
      prisonerId = prisonerId,
      slotDate = startDate,
      visitStatus = VisitStatus.BOOKED,
    )
    visitEntityHelper.createContact(visit = visit1, name = "Jane Doe", phone = "01234 098765")
    visit1 = visitEntityHelper.save(visit1)

    var visit2 = visitEntityHelper.create(
      sessionTemplate = sessionTemplateDefault,
      prisonerId = prisonerId,
      slotDate = startDate.plusWeeks(1),
      visitStatus = VisitStatus.BOOKED,
    )
    visitEntityHelper.createContact(visit = visit2, name = "Jane Doe", phone = "01234 098765")
    visit2 = visitEntityHelper.save(visit2)

    // create application to update visit 1
    var updateVisitApplication = applicationEntityHelper.create(visit1)
    updateVisitApplication.visitId = visit1.id
    // update visit to change application slot to existing slot
    updateVisitApplication.sessionSlotId = visit2.sessionSlotId
    updateVisitApplication.applicationStatus = IN_PROGRESS
    updateVisitApplication = applicationEntityHelper.save(updateVisitApplication)

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, updateVisitApplication.reference)

    // Then
    responseSpec
      .expectStatus().isEqualTo(UNPROCESSABLE_CONTENT.value())

    val validationErrorResponse = getValidationErrorResponse(responseSpec)
    assertThat(validationErrorResponse.validationErrors.size).isEqualTo(1)
    assertThat(validationErrorResponse.validationErrors).contains(APPLICATION_INVALID_VISIT_ALREADY_BOOKED)
  }

  @Test
  fun `when prisoner is on remand and booked visits do not exceed the remand limit for the week visit is booked successfully - public service`() {
    // Given
    val today = LocalDate.now()
    prisonEntityHelper.create(prisonCode = remandPrisonCode, remandVisitLimitPerWeek = 2, weekStartDay = DayOfWeek.MONDAY)
    val mondayVisitDate = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId = remandPrisonerId, prisonCode = remandPrisonCode, convictedStatus = "Remand")
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(remandPrisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(remandPrisonerId, "$remandPrisonCode-C-1-C001")
    val remandPrisonerApplicationInProgress = createApplication(prisonerId = remandPrisonerId, prisonCode = remandPrisonCode, userType = UserType.PUBLIC, applicationDate = today)

    // only 1 booked visit for the week
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate, VisitStatus.BOOKED)

    // 1 canceled visit for the week
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.plusDays(1), VisitStatus.CANCELLED)
    // 1 booked visit for last week - Sunday
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.minusDays(1), VisitStatus.BOOKED)
    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, remandPrisonerApplicationInProgress.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when prisoner is on remand and booked NONE visits would exceed the remand limit for the week visit is booked successfully - public service`() {
    // Given
    val today = LocalDate.now()
    prisonEntityHelper.create(prisonCode = remandPrisonCode, remandVisitLimitPerWeek = 2, weekStartDay = DayOfWeek.MONDAY)
    val mondayVisitDate = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId = remandPrisonerId, prisonCode = remandPrisonCode, convictedStatus = "Remand")
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(remandPrisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(remandPrisonerId, "$remandPrisonCode-C-1-C001")
    val remandPrisonerApplicationInProgress = createApplication(prisonerId = remandPrisonerId, prisonCode = remandPrisonCode, userType = UserType.PUBLIC, applicationDate = today)

    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate, VisitStatus.BOOKED)
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.plusDays(1), VisitStatus.BOOKED, visitOrderRestrictionType = NONE)

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, remandPrisonerApplicationInProgress.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when prisoner is on remand and target session has no visit order restriction then remand limit is ignored - public service`() {
    // Given
    val today = LocalDate.now()
    prisonEntityHelper.create(prisonCode = remandPrisonCode, remandVisitLimitPerWeek = 2, weekStartDay = DayOfWeek.MONDAY)
    val mondayVisitDate = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId = remandPrisonerId, prisonCode = remandPrisonCode, convictedStatus = "Remand")
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(remandPrisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(remandPrisonerId, "$remandPrisonCode-C-1-C001")
    val remandPrisonerApplicationInProgress = createApplication(
      prisonerId = remandPrisonerId,
      prisonCode = remandPrisonCode,
      userType = UserType.PUBLIC,
      applicationDate = today,
      visitOrderRestrictionType = NONE,
    )

    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate, VisitStatus.BOOKED)
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.plusDays(1), VisitStatus.BOOKED)

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, remandPrisonerApplicationInProgress.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @ParameterizedTest
  @CsvSource("BOOKED, AUTO_APPROVED, true", "COMPLETED, CONDUCTED, true", "COMPLETED, NOT_CONDUCTED, true", "CANCELLED, CANCELLED, false")
  fun `remand weekly limit counts booked and completed visits - public service`(status: VisitStatus, subStatus: VisitSubStatus, limitReached: Boolean) {
    // Given
    prisonEntityHelper.create(prisonCode = remandPrisonCode, remandVisitLimitPerWeek = 2, weekStartDay = DayOfWeek.MONDAY)
    val mondayVisitDate = LocalDate.now().with(TemporalAdjusters.next(DayOfWeek.MONDAY))

    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId = remandPrisonerId, prisonCode = remandPrisonCode, convictedStatus = "Remand")
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(remandPrisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(remandPrisonerId, "$remandPrisonCode-C-1-C001")
    val remandPrisonerApplicationInProgress = createApplication(
      prisonerId = remandPrisonerId,
      prisonCode = remandPrisonCode,
      userType = UserType.PUBLIC,
      applicationDate = mondayVisitDate.plusDays(3),
    )

    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate, status, visitSubStatus = subStatus)
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.plusDays(1), VisitStatus.BOOKED)

    // 1 canceled visit for the week
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.plusDays(2), VisitStatus.CANCELLED)

    // 1 booked visit for last week - Sunday
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.minusDays(1), VisitStatus.BOOKED)
    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, remandPrisonerApplicationInProgress.reference)

    // Then
    if (limitReached) {
      responseSpec.expectStatus().isEqualTo(UNPROCESSABLE_CONTENT.value())
      assertThat(getValidationErrorResponse(responseSpec).validationErrors).containsExactly(APPLICATION_INVALID_REMAND_VISIT_LIMIT_FOR_WEEK_REACHED)
    } else {
      responseSpec.expectStatus().isOk
    }
  }

  @Test
  fun `when prisoner is convicted and booked visits exceeds the remand limit for the week visit is booked successfully - public service`() {
    // Given
    prisonEntityHelper.create(prisonCode = remandPrisonCode, remandVisitLimitPerWeek = 2, weekStartDay = DayOfWeek.MONDAY)
    val today = LocalDate.now()
    val mondayVisitDate = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val visitBalance = VisitBalancesDto(remainingVo = 5, remainingPvo = 5)

    // prisoner's conviction status has changed to Convicted
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId = remandPrisonerId, prisonCode = remandPrisonCode, convictedStatus = "Convicted")
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(remandPrisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(remandPrisonerId, "$remandPrisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(remandPrisonerId, visitBalance)

    val remandPrisonerApplicationInProgress = createApplication(
      prisonerId = remandPrisonerId,
      prisonCode = remandPrisonCode,
      userType = UserType.PUBLIC,
      applicationDate = today,
    )

    // 2 visits booked for the week
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate, VisitStatus.BOOKED)
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.plusDays(1), VisitStatus.BOOKED)

    // 1 canceled visit for the week
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.plusDays(2), VisitStatus.CANCELLED)

    // 1 booked visit for last week - Sunday
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.minusDays(1), VisitStatus.BOOKED)
    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, remandPrisonerApplicationInProgress.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when prisoner is on remand and booked visits exceeds the remand limit for the week - visit is booked successfully - staff service`() {
    // Given
    val today = LocalDate.now()
    prisonEntityHelper.create(prisonCode = remandPrisonCode, remandVisitLimitPerWeek = 2, weekStartDay = DayOfWeek.MONDAY)
    val mondayVisitDate = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId = remandPrisonerId, prisonCode = remandPrisonCode, convictedStatus = "Remand")
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(remandPrisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(remandPrisonerId, "$remandPrisonCode-C-1-C001")
    val remandPrisonerApplicationInProgress = createApplication(
      prisonerId = remandPrisonerId,
      prisonCode = remandPrisonCode,
      userType = UserType.STAFF,
      applicationDate = today,
    )

    // 2 visits booked for the week
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate, VisitStatus.BOOKED)
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.plusDays(1), VisitStatus.BOOKED)

    // 1 canceled visit for the week
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.plusDays(2), VisitStatus.CANCELLED)

    // 1 booked visit for last week - Sunday
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.minusDays(1), VisitStatus.BOOKED)

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, remandPrisonerApplicationInProgress.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when prisoner is convicted and booked visits exceeds the remand limit for the week - visit is booked successfully - staff service`() {
    // Given
    val today = LocalDate.now()
    prisonEntityHelper.create(prisonCode = remandPrisonCode, remandVisitLimitPerWeek = 2, weekStartDay = DayOfWeek.MONDAY)
    val mondayVisitDate = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val visitBalance = VisitBalancesDto(remainingVo = 5, remainingPvo = 5)

    // prisoner's conviction status has changed to Convicted
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId = remandPrisonerId, prisonCode = remandPrisonCode, convictedStatus = "Convicted")
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(remandPrisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(remandPrisonerId, "$remandPrisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(remandPrisonerId, visitBalance)

    val remandPrisonerApplicationInProgress = createApplication(
      prisonerId = remandPrisonerId,
      prisonCode = remandPrisonCode,
      userType = UserType.STAFF,
      applicationDate = today,
    )

    // 2 visits booked for the week
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate, VisitStatus.BOOKED)
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.plusDays(1), VisitStatus.BOOKED)

    // 1 canceled visit for the week
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.plusDays(2), VisitStatus.CANCELLED)

    // 1 booked visit for last week - Sunday
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.minusDays(1), VisitStatus.BOOKED)

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, remandPrisonerApplicationInProgress.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when prisoner is on remand and a visit is being updated and booked visits do not exceed the remand limit for the week visit is booked successfully - public service`() {
    // Given
    prisonEntityHelper.create(prisonCode = remandPrisonCode, remandVisitLimitPerWeek = 2, weekStartDay = DayOfWeek.MONDAY)
    val today = LocalDate.now()
    val mondayVisitDate = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val futureVisitDate = today.plusWeeks(1)

    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId = remandPrisonerId, prisonCode = remandPrisonCode, convictedStatus = "Remand")
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(remandPrisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(remandPrisonerId, "$remandPrisonCode-C-1-C001")

    val sessionTemplateToday = sessionTemplateEntityHelper.create(prisonCode = remandPrisonCode, dayOfWeek = today.dayOfWeek)
    val sessionSlotToday = sessionSlotEntityHelper.create(sessionTemplateToday, today)
    val visit = createVisit(remandPrisonerId, remandPrisonCode, futureVisitDate, VisitStatus.BOOKED)

    var updateVisitApplication = applicationEntityHelper.create(visit, userType = UserType.PUBLIC)
    updateVisitApplication.visitId = visit.id

    // update visit to change application slot to today
    updateVisitApplication.sessionSlotId = sessionSlotToday.id
    updateVisitApplication.applicationStatus = IN_PROGRESS
    updateVisitApplication = applicationEntityHelper.save(updateVisitApplication)

    // only 1 booked visit for the week
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate, VisitStatus.BOOKED)

    // 1 canceled visit for the week
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.plusDays(1), VisitStatus.CANCELLED)
    // 1 booked visit for last week - Sunday
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.minusDays(1), VisitStatus.BOOKED)
    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, updateVisitApplication.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when prisoner is on remand and a visit is being updated to a different week and booked visits exceeds the remand limit for the week an exception is thrown - public service`() {
    // Given
    val today = LocalDate.now()
    val futureVisitDate = today.plusWeeks(1)
    prisonEntityHelper.create(prisonCode = remandPrisonCode, remandVisitLimitPerWeek = 2, weekStartDay = DayOfWeek.MONDAY)
    val mondayVisitDate = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    val sessionTemplateToday = sessionTemplateEntityHelper.create(prisonCode = remandPrisonCode, dayOfWeek = today.dayOfWeek)
    val sessionSlotToday = sessionSlotEntityHelper.create(sessionTemplateToday, today)

    // visit for next week
    val visit = createVisit(remandPrisonerId, remandPrisonCode, futureVisitDate, VisitStatus.BOOKED)

    // visit for next week is being updated to this week but remand limit reached
    var updateVisitApplication = applicationEntityHelper.create(visit, userType = UserType.PUBLIC)
    updateVisitApplication.visitId = visit.id

    // update visit to change application slot to today
    updateVisitApplication.sessionSlotId = sessionSlotToday.id
    updateVisitApplication.applicationStatus = IN_PROGRESS
    updateVisitApplication = applicationEntityHelper.save(updateVisitApplication)

    // Remand prisoner
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId = remandPrisonerId, prisonCode = remandPrisonCode, convictedStatus = "Remand")
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(remandPrisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(remandPrisonerId, "$remandPrisonCode-C-1-C001")

    // 2 visits booked for the week
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate, VisitStatus.BOOKED)
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.plusDays(1), VisitStatus.BOOKED)

    // 1 canceled visit for the week
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.plusDays(2), VisitStatus.CANCELLED)

    // 1 booked visit for last week - Sunday
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.minusDays(1), VisitStatus.BOOKED)
    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, updateVisitApplication.reference)

    // Then
    responseSpec.expectStatus().isEqualTo(UNPROCESSABLE_CONTENT.value())

    val validationErrorResponse = getValidationErrorResponse(responseSpec)
    assertThat(validationErrorResponse.validationErrors.size).isEqualTo(1)
    assertThat(validationErrorResponse.validationErrors).contains(APPLICATION_INVALID_REMAND_VISIT_LIMIT_FOR_WEEK_REACHED)
  }

  @Test
  fun `when prisoner is on remand and a visit is being updated but session slot not changed and booked visits exceeds the remand limit the visit is still booked successfully - public service`() {
    // Given
    val today = LocalDate.now()
    prisonEntityHelper.create(prisonCode = remandPrisonCode, remandVisitLimitPerWeek = 2, weekStartDay = DayOfWeek.MONDAY)
    val mondayVisitDateNextWeek = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusWeeks(1)

    // visit is for today + 1 week
    val visit = createVisit(remandPrisonerId, remandPrisonCode, today.plusWeeks(1), VisitStatus.BOOKED)
    // 3 visits booked for the same week, exceeds the limit of 2
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDateNextWeek, VisitStatus.BOOKED)
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDateNextWeek.plusDays(1), VisitStatus.BOOKED)
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDateNextWeek.plusDays(2), VisitStatus.BOOKED)

    // visit
    var updateVisitApplication = applicationEntityHelper.create(visit, userType = UserType.PUBLIC)
    updateVisitApplication.visitId = visit.id

    // update visit but no change to session times
    updateVisitApplication.sessionSlotId = visit.sessionSlotId
    updateVisitApplication.applicationStatus = IN_PROGRESS
    updateVisitApplication = applicationEntityHelper.save(updateVisitApplication)

    // Remand prisoner
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId = remandPrisonerId, prisonCode = remandPrisonCode, convictedStatus = "Remand")
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(remandPrisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(remandPrisonerId, "$remandPrisonCode-C-1-C001")

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, updateVisitApplication.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when prisoner is on remand and a visit is being updated but session slot changed and booked visits does not exceed the remand limit visit is booked successfully - public service`() {
    // Given
    val today = LocalDate.now()
    prisonEntityHelper.create(prisonCode = remandPrisonCode, remandVisitLimitPerWeek = 2, weekStartDay = DayOfWeek.MONDAY)
    val mondayVisitDateNextWeek = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusWeeks(1)
    val sessionTemplate = sessionTemplateEntityHelper.create(prisonCode = remandPrisonCode, dayOfWeek = today.dayOfWeek)
    val sessionSlotNextWeek = sessionSlotEntityHelper.create(sessionTemplate, today.plusWeeks(1))

    // visit is for today + 1 week
    val visit = createVisit(remandPrisonerId, remandPrisonCode, today.plusWeeks(1), VisitStatus.BOOKED)
    // 1 more visit booked for the week, remand limit is also 2, this + above visit makes it 2 for the week
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDateNextWeek, VisitStatus.BOOKED)

    // visit
    var updateVisitApplication = applicationEntityHelper.create(visit, userType = UserType.PUBLIC)
    updateVisitApplication.visitId = visit.id

    // update visit - changes session slot (same date but different session)
    updateVisitApplication.sessionSlotId = sessionSlotNextWeek.id
    updateVisitApplication.applicationStatus = IN_PROGRESS
    updateVisitApplication = applicationEntityHelper.save(updateVisitApplication)

    // Remand prisoner
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId = remandPrisonerId, prisonCode = remandPrisonCode, convictedStatus = "Remand")
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(remandPrisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(remandPrisonerId, "$remandPrisonCode-C-1-C001")

    // 1 canceled visit for the week
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDateNextWeek.plusDays(3), VisitStatus.CANCELLED)

    // 1 booked visit for this week - Sunday
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDateNextWeek.minusDays(1), VisitStatus.BOOKED)
    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, updateVisitApplication.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when prisoner is on remand and a visit is being updated but session slot changed and booked visits exceeds the remand limit an exception is thrown - public service`() {
    // Given
    val today = LocalDate.now()
    prisonEntityHelper.create(prisonCode = remandPrisonCode, remandVisitLimitPerWeek = 2, weekStartDay = DayOfWeek.MONDAY)
    val mondayVisitDateNextWeek = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusWeeks(1)
    val sessionTemplate = sessionTemplateEntityHelper.create(prisonCode = remandPrisonCode, dayOfWeek = today.dayOfWeek)
    val sessionSlotNextWeek = sessionSlotEntityHelper.create(sessionTemplate, today.plusWeeks(1))

    // visit is for today + 1 week
    val visit = createVisit(remandPrisonerId, remandPrisonCode, today.plusWeeks(1), VisitStatus.BOOKED)
    // 2 more visits booked for the week, remand limit is 2, this + above visit makes it 3 for the week
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDateNextWeek, VisitStatus.BOOKED)
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDateNextWeek.plusDays(1), VisitStatus.BOOKED)

    // visit
    var updateVisitApplication = applicationEntityHelper.create(visit, userType = UserType.PUBLIC)
    updateVisitApplication.visitId = visit.id

    // update visit - changes session slot (same date but different session)
    updateVisitApplication.sessionSlotId = sessionSlotNextWeek.id
    updateVisitApplication.applicationStatus = IN_PROGRESS
    updateVisitApplication = applicationEntityHelper.save(updateVisitApplication)

    // Remand prisoner
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId = remandPrisonerId, prisonCode = remandPrisonCode, convictedStatus = "Remand")
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(remandPrisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(remandPrisonerId, "$remandPrisonCode-C-1-C001")

    // 1 canceled visit for the week
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDateNextWeek.plusDays(3), VisitStatus.CANCELLED)

    // 1 booked visit for this week - Sunday
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDateNextWeek.minusDays(1), VisitStatus.BOOKED)
    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, updateVisitApplication.reference)

    // Then
    responseSpec.expectStatus().isEqualTo(UNPROCESSABLE_CONTENT.value())

    val validationErrorResponse = getValidationErrorResponse(responseSpec)
    assertThat(validationErrorResponse.validationErrors.size).isEqualTo(1)
    assertThat(validationErrorResponse.validationErrors).contains(APPLICATION_INVALID_REMAND_VISIT_LIMIT_FOR_WEEK_REACHED)
  }

  @Test
  fun `when prisoner is convicted and a visit is being updated and booked visits do not exceed the remand limit for the week visit is booked successfully - public service`() {
    // Given
    val today = LocalDate.now()
    val futureVisitDate = today.plusWeeks(1)
    prisonEntityHelper.create(prisonCode = remandPrisonCode, remandVisitLimitPerWeek = 2, weekStartDay = DayOfWeek.MONDAY)
    val mondayVisitDate = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val visitBalance = VisitBalancesDto(remainingVo = 5, remainingPvo = 5)

    val sessionTemplateToday = sessionTemplateEntityHelper.create(prisonCode = remandPrisonCode, dayOfWeek = today.dayOfWeek)
    val sessionSlotToday = sessionSlotEntityHelper.create(sessionTemplateToday, today)

    // visit for next week
    val visit = createVisit(remandPrisonerId, remandPrisonCode, futureVisitDate, VisitStatus.BOOKED)

    // visit for next week is being updated to this week
    var updateVisitApplication = applicationEntityHelper.create(visit, userType = UserType.PUBLIC)
    updateVisitApplication.visitId = visit.id

    // update visit to change application slot to today
    updateVisitApplication.sessionSlotId = sessionSlotToday.id
    updateVisitApplication.applicationStatus = IN_PROGRESS
    updateVisitApplication = applicationEntityHelper.save(updateVisitApplication)

    // prisoner's conviction status has changed to Convicted
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId = remandPrisonerId, prisonCode = remandPrisonCode, convictedStatus = "Convicted")
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(remandPrisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(remandPrisonerId, "$remandPrisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(remandPrisonerId, visitBalance)

    // 2 visits booked for the week
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate, VisitStatus.BOOKED)
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.plusDays(1), VisitStatus.BOOKED)

    // 1 canceled visit for the week
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.plusDays(2), VisitStatus.CANCELLED)

    // 1 booked visit for last week - Sunday
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.minusDays(1), VisitStatus.BOOKED)
    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, updateVisitApplication.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when prisoner is on remand and a visit is being updated and booked visits exceeds the remand limit for the week - visit is booked successfully - staff service`() {
    // Given
    val today = LocalDate.now()
    val futureVisitDate = today.plusWeeks(1)
    prisonEntityHelper.create(prisonCode = remandPrisonCode, remandVisitLimitPerWeek = 2, weekStartDay = DayOfWeek.MONDAY)
    val mondayVisitDate = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    val sessionTemplateToday = sessionTemplateEntityHelper.create(prisonCode = remandPrisonCode, dayOfWeek = today.dayOfWeek)
    val sessionSlotToday = sessionSlotEntityHelper.create(sessionTemplateToday, today)

    // visit for next week
    val visit = createVisit(remandPrisonerId, remandPrisonCode, futureVisitDate, VisitStatus.BOOKED)

    // visit for next week is being updated to this week but remand limit reached
    var updateVisitApplication = applicationEntityHelper.create(visit, userType = UserType.STAFF)
    updateVisitApplication.visitId = visit.id

    // update visit to change application slot to today
    updateVisitApplication.sessionSlotId = sessionSlotToday.id
    updateVisitApplication.applicationStatus = IN_PROGRESS
    updateVisitApplication = applicationEntityHelper.save(updateVisitApplication)

    // Remand prisoner
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId = remandPrisonerId, prisonCode = remandPrisonCode, convictedStatus = "Remand")
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(remandPrisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(remandPrisonerId, "$remandPrisonCode-C-1-C001")

    // 2 visits booked for the week
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate, VisitStatus.BOOKED)
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.plusDays(1), VisitStatus.BOOKED)

    // 1 canceled visit for the week
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.plusDays(2), VisitStatus.CANCELLED)

    // 1 booked visit for last week - Sunday
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.minusDays(1), VisitStatus.BOOKED)
    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, updateVisitApplication.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when prisoner is convicted and a visit is being updated and booked visits do not exceed the remand limit for the week visit is booked successfully - staff service`() {
    // Given
    val today = LocalDate.now()
    val futureVisitDate = today.plusWeeks(1)
    prisonEntityHelper.create(prisonCode = remandPrisonCode, remandVisitLimitPerWeek = 2, weekStartDay = DayOfWeek.MONDAY)
    val mondayVisitDate = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val visitBalance = VisitBalancesDto(remainingVo = 5, remainingPvo = 5)

    val sessionTemplateToday = sessionTemplateEntityHelper.create(prisonCode = remandPrisonCode, dayOfWeek = today.dayOfWeek)
    val sessionSlotToday = sessionSlotEntityHelper.create(sessionTemplateToday, today)

    // visit for next week
    val visit = createVisit(remandPrisonerId, remandPrisonCode, futureVisitDate, VisitStatus.BOOKED)

    // visit for next week is being updated to this week
    var updateVisitApplication = applicationEntityHelper.create(visit, userType = UserType.STAFF)
    updateVisitApplication.visitId = visit.id

    // update visit to change application slot to today
    updateVisitApplication.sessionSlotId = sessionSlotToday.id
    updateVisitApplication.applicationStatus = IN_PROGRESS
    updateVisitApplication = applicationEntityHelper.save(updateVisitApplication)

    // prisoner's conviction status has changed to Convicted
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId = remandPrisonerId, prisonCode = remandPrisonCode, convictedStatus = "Convicted")
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(remandPrisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(remandPrisonerId, "$remandPrisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(remandPrisonerId, visitBalance)

    // 2 visits booked for the week
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate, VisitStatus.BOOKED)
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.plusDays(1), VisitStatus.BOOKED)

    // 1 canceled visit for the week
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.plusDays(2), VisitStatus.CANCELLED)

    // 1 booked visit for last week - Sunday
    createVisit(remandPrisonerId, remandPrisonCode, mondayVisitDate.minusDays(1), VisitStatus.BOOKED)
    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, updateVisitApplication.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when public application has no pending VOs an exception is thrown`() {
    // Given
    val visitBalance = VisitBalancesDto(remainingVo = -2, remainingPvo = 0)
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId = prisonerId, prisonCode = prisonCode, convictedStatus = "Convicted")
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetVisitBalances(prisonerId, visitBalance)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, reservedPublicApplication.reference)

    // Then
    responseSpec
      .expectStatus().isEqualTo(UNPROCESSABLE_CONTENT.value())

    val validationErrorResponse = getValidationErrorResponse(responseSpec)
    assertThat(validationErrorResponse.validationErrors.size).isEqualTo(1)
    assertThat(validationErrorResponse.validationErrors).contains(APPLICATION_INVALID_NO_VO_BALANCE)
  }

  @Test
  fun `when call to visit balances returns 404 a validation exception is thrown citing no available VOs`() {
    // Given
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId = prisonerId, prisonCode = prisonCode, convictedStatus = "Convicted")
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    // call to visit balances returns 404
    prisonApiMockServer.stubGetVisitBalances(prisonerId, null)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, reservedPublicApplication.reference)

    // Then
    responseSpec
      .expectStatus().isEqualTo(UNPROCESSABLE_CONTENT.value())

    val validationErrorResponse = getValidationErrorResponse(responseSpec)
    assertThat(validationErrorResponse.validationErrors.size).isEqualTo(1)
    assertThat(validationErrorResponse.validationErrors).contains(APPLICATION_INVALID_NO_VO_BALANCE)
  }

  @Test
  fun `when public application has pending VOs visit is booked successfully`() {
    // Given
    val visitBalance = VisitBalancesDto(remainingVo = 5, remainingPvo = 0)
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId = prisonerId, prisonCode = prisonCode, convictedStatus = "Convicted")
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetVisitBalances(prisonerId, visitBalance)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, reservedPublicApplication.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when public application has pending PVOs visit is booked successfully`() {
    // Given
    val visitBalance = VisitBalancesDto(remainingVo = 0, remainingPvo = 5)
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId = prisonerId, prisonCode = prisonCode, convictedStatus = "Convicted")
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetVisitBalances(prisonerId, visitBalance)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, reservedPublicApplication.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when public application has a remand prisoner, VO validation is skipped`() {
    // Given
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId = prisonerId, prisonCode = prisonCode, convictedStatus = "Remand")
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, reservedPublicApplication.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when public application has a prisoner with unknown conviction status, VO validation is still applied`() {
    // Given
    val visitBalance = VisitBalancesDto(remainingVo = 5, remainingPvo = 0)
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId = prisonerId, prisonCode = prisonCode, convictedStatus = null)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetVisitBalances(prisonerId, visitBalance)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, reservedPublicApplication.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when session has no pending capacity an exception is thrown`() {
    // Given
    val visitBalance = VisitBalancesDto(remainingVo = 5, remainingPvo = 0)
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetVisitBalances(prisonerId, visitBalance)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")

    // sessionTemplate has open capacity of 1
    val sessionTemplate = sessionTemplateEntityHelper.create(openCapacity = 1, closedCapacity = 0)

    val application = applicationEntityHelper.create(
      prisonerId = prisonerId,
      prisonCode = prisonCode,
      sessionTemplate = sessionTemplate,
      applicationStatus = IN_PROGRESS,
      userType = UserType.PUBLIC,
    )

    // visit added and capacity filled
    visitEntityHelper.create(
      sessionTemplate = sessionTemplate,
      prisonerId = "QW1",
      slotDate = application.sessionSlot.slotDate,
      visitStatus = VisitStatus.BOOKED,
      prisonCode = application.prison.code,
    )

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, application.reference)

    // Then
    responseSpec
      .expectStatus().isEqualTo(UNPROCESSABLE_CONTENT.value())

    val validationErrorResponse = getValidationErrorResponse(responseSpec)
    assertThat(validationErrorResponse.validationErrors.size).isEqualTo(1)
    assertThat(validationErrorResponse.validationErrors).contains(APPLICATION_INVALID_NO_SLOT_CAPACITY)
  }

  @Test
  fun `when session has no pending capacity and no VO balance an exception is thrown with multiple error messages`() {
    // Given
    val visitBalance = VisitBalancesDto(remainingVo = 0, remainingPvo = 0)
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetVisitBalances(prisonerId, visitBalance)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")

    // sessionTemplate has open capacity of 1
    val sessionTemplate = sessionTemplateEntityHelper.create(openCapacity = 1, closedCapacity = 0)

    val application = applicationEntityHelper.create(
      prisonerId = prisonerId,
      prisonCode = prisonCode,
      sessionTemplate = sessionTemplate,
      applicationStatus = IN_PROGRESS,
      userType = UserType.PUBLIC,
    )

    // visit added and capacity filled
    visitEntityHelper.create(
      sessionTemplate = sessionTemplate,
      prisonerId = "QW1",
      slotDate = application.sessionSlot.slotDate,
      visitStatus = VisitStatus.BOOKED,
      prisonCode = application.prison.code,
    )

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, application.reference)

    // Then
    responseSpec
      .expectStatus().isEqualTo(UNPROCESSABLE_CONTENT.value())

    val validationErrorResponse = getValidationErrorResponse(responseSpec)
    assertThat(validationErrorResponse.validationErrors.size).isEqualTo(2)
    assertThat(validationErrorResponse.validationErrors).contains(APPLICATION_INVALID_NO_SLOT_CAPACITY)
    assertThat(validationErrorResponse.validationErrors).contains(APPLICATION_INVALID_NO_VO_BALANCE)
  }

  @Test
  fun `when session has pending open capacity visit is booked successfully`() {
    // Given
    val visitBalance = VisitBalancesDto(remainingVo = 5, remainingPvo = 0)
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetVisitBalances(prisonerId, visitBalance)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")

    // sessionTemplate has open capacity of 1
    val sessionTemplate = sessionTemplateEntityHelper.create(openCapacity = 2, closedCapacity = 0)

    val application = applicationEntityHelper.create(
      prisonerId = prisonerId,
      prisonCode = prisonCode,
      sessionTemplate = sessionTemplate,
      applicationStatus = IN_PROGRESS,
      userType = UserType.PUBLIC,
    )

    // visit added but capacity still there
    visitEntityHelper.create(
      sessionTemplate = sessionTemplate,
      prisonerId = "QW1",
      slotDate = application.sessionSlot.slotDate,
      visitStatus = VisitStatus.BOOKED,
      prisonCode = application.prison.code,
    )
    applicationEntityHelper.createContact(application = application, name = "Jane Doe", phone = "01234 098765", email = "email@example.com")
    applicationEntityHelper.createVisitor(application = application, nomisPersonId = 321L, visitContact = true)
    applicationEntityHelper.save(application)

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, application.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when session has pending closed capacity visit is booked successfully`() {
    // Given
    val visitBalance = VisitBalancesDto(remainingVo = 5, remainingPvo = 0)
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetVisitBalances(prisonerId, visitBalance)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")

    // sessionTemplate has open capacity of 1
    val sessionTemplate = sessionTemplateEntityHelper.create(openCapacity = 0, closedCapacity = 2)

    val application = applicationEntityHelper.create(
      prisonerId = prisonerId,
      prisonCode = prisonCode,
      sessionTemplate = sessionTemplate,
      applicationStatus = IN_PROGRESS,
      userType = UserType.PUBLIC,
      visitRestriction = VisitRestriction.CLOSED,
    )
    applicationEntityHelper.createContact(application = application, name = "Jane Doe", phone = "01234 098765", email = "email@example.com")
    applicationEntityHelper.createVisitor(application = application, nomisPersonId = 321L, visitContact = true)
    applicationEntityHelper.save(application)

    // visit added but capacity still there
    visitEntityHelper.create(
      sessionTemplate = sessionTemplate,
      prisonerId = "QW1",
      slotDate = application.sessionSlot.slotDate,
      visitStatus = VisitStatus.BOOKED,
      prisonCode = application.prison.code,
      visitRestriction = VisitRestriction.CLOSED,
    )

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, application.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when visit date for staff application has been blocked after application created then validation fails`() {
    // Given
    val applicationReference = reservedStaffApplication.reference
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(prisonerId, VisitBalancesDto(remainingVo = 5, remainingPvo = 5))

    // add application date to the list of blocked dates for prison
    callAddPrisonExcludeDate(webTestClient, roleVisitSchedulerHttpHeaders, prisonCode, reservedStaffApplication.sessionSlot.slotDate, actionedBy = "STAFF_USER")

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, applicationReference)

    // Then
    responseSpec.expectStatus().isEqualTo(UNPROCESSABLE_CONTENT.value())

    val validationErrorResponse = getValidationErrorResponse(responseSpec)
    assertThat(validationErrorResponse.validationErrors.size).isEqualTo(1)
    assertThat(validationErrorResponse.validationErrors).contains(APPLICATION_INVALID_VISIT_DATE_BLOCKED)
  }

  @Test
  fun `when visit date for public application has been blocked after application created then validation fails`() {
    // Given
    val applicationReference = reservedPublicApplication.reference
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(prisonerId, VisitBalancesDto(remainingVo = 5, remainingPvo = 5))

    // add application date to the list of blocked dates for prison
    callAddPrisonExcludeDate(webTestClient, roleVisitSchedulerHttpHeaders, prisonCode, reservedStaffApplication.sessionSlot.slotDate, actionedBy = "STAFF_USER")

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, applicationReference)

    // Then
    responseSpec.expectStatus().isEqualTo(UNPROCESSABLE_CONTENT.value())

    val validationErrorResponse = getValidationErrorResponse(responseSpec)
    assertThat(validationErrorResponse.validationErrors.size).isEqualTo(1)
    assertThat(validationErrorResponse.validationErrors).contains(APPLICATION_INVALID_VISIT_DATE_BLOCKED)
  }

  @Test
  fun `when a different date for staff application has been blocked after application created then booking is successful`() {
    // Given
    val applicationReference = reservedStaffApplication.reference
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(prisonerId, VisitBalancesDto(remainingVo = 5, remainingPvo = 5))

    // a different date, not application date to the list of blocked dates for prison
    callAddPrisonExcludeDate(webTestClient, roleVisitSchedulerHttpHeaders, prisonCode, reservedStaffApplication.sessionSlot.slotDate.plusDays(1), actionedBy = "STAFF_USER")

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, applicationReference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when a different date for public application has been blocked after application created then booking is successful`() {
    // Given
    val applicationReference = reservedPublicApplication.reference
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(prisonerId, VisitBalancesDto(remainingVo = 5, remainingPvo = 5))

    // a different date, not application date to the list of blocked dates for prison
    callAddPrisonExcludeDate(webTestClient, roleVisitSchedulerHttpHeaders, prisonCode, reservedStaffApplication.sessionSlot.slotDate.plusDays(1), actionedBy = "STAFF_USER")

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, applicationReference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when date blocked for a different prison after staff application created then booking is successful`() {
    // Given
    val otherPrisonCode = "XYZ"
    val applicationReference = reservedStaffApplication.reference
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(prisonerId, VisitBalancesDto(remainingVo = 5, remainingPvo = 5))

    // date blocked at a different prison
    callAddPrisonExcludeDate(webTestClient, roleVisitSchedulerHttpHeaders, otherPrisonCode, reservedStaffApplication.sessionSlot.slotDate, actionedBy = "STAFF_USER")

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, applicationReference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when date blocked for a different prison after public application created then booking is successful`() {
    // Given
    val otherPrisonCode = "XYZ"
    val applicationReference = reservedPublicApplication.reference
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(prisonerId, VisitBalancesDto(remainingVo = 5, remainingPvo = 5))

    // date blocked at a different prison
    callAddPrisonExcludeDate(webTestClient, roleVisitSchedulerHttpHeaders, otherPrisonCode, reservedStaffApplication.sessionSlot.slotDate, actionedBy = "STAFF_USER")

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, applicationReference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when staff application is being updated to a date which is blocked then validation fails`() {
    // Given
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(prisonerId, VisitBalancesDto(remainingVo = 5, remainingPvo = 5))

    var visit1 = visitEntityHelper.create(
      sessionTemplate = sessionTemplateDefault,
      prisonerId = prisonerId,
      slotDate = startDate,
      visitStatus = VisitStatus.BOOKED,
      userType = UserType.STAFF,
      prisonCode = prisonCode,
    )
    visitEntityHelper.createContact(visit = visit1, name = "Jane Doe", phone = "01234 098765")
    visit1 = visitEntityHelper.save(visit1)

    val newSessionSlot = sessionSlotEntityHelper.create(
      sessionTemplateReference = sessionTemplateDefault.reference,
      prisonId = visit1.prisonId,
      slotDate = visit1.sessionSlot.slotDate.plusDays(7),
    )

    // create application to update visit 1
    var updateVisitApplication = applicationEntityHelper.create(visit1)
    updateVisitApplication.visitId = visit1.id
    updateVisitApplication.sessionSlot = newSessionSlot
    updateVisitApplication.sessionSlotId = newSessionSlot.id
    updateVisitApplication.applicationStatus = IN_PROGRESS
    updateVisitApplication = applicationEntityHelper.save(updateVisitApplication)

    // add new application date to the list of blocked dates for prison
    callAddPrisonExcludeDate(webTestClient, roleVisitSchedulerHttpHeaders, prisonCode, updateVisitApplication.sessionSlot.slotDate, actionedBy = "STAFF_USER")

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, updateVisitApplication.reference)

    // Then
    responseSpec.expectStatus().isEqualTo(UNPROCESSABLE_CONTENT.value())

    val validationErrorResponse = getValidationErrorResponse(responseSpec)
    assertThat(validationErrorResponse.validationErrors.size).isEqualTo(1)
    assertThat(validationErrorResponse.validationErrors).contains(APPLICATION_INVALID_VISIT_DATE_BLOCKED)
  }

  @Test
  fun `when public application is being updated to a date which is blocked then validation fails`() {
    // Given
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(prisonerId, VisitBalancesDto(remainingVo = 5, remainingPvo = 5))

    var visit1 = visitEntityHelper.create(
      sessionTemplate = sessionTemplateDefault,
      prisonerId = prisonerId,
      slotDate = startDate,
      visitStatus = VisitStatus.BOOKED,
      userType = UserType.PUBLIC,
      prisonCode = prisonCode,
    )
    visitEntityHelper.createContact(visit = visit1, name = "Jane Doe", phone = "01234 098765")
    visit1 = visitEntityHelper.save(visit1)

    val newSessionSlot = sessionSlotEntityHelper.create(
      sessionTemplateReference = sessionTemplateDefault.reference,
      prisonId = visit1.prisonId,
      slotDate = visit1.sessionSlot.slotDate.plusDays(7),
    )

    // create application to update visit 1
    var updateVisitApplication = applicationEntityHelper.create(visit1, UserType.PUBLIC)
    updateVisitApplication.visitId = visit1.id
    updateVisitApplication.sessionSlot = newSessionSlot
    updateVisitApplication.sessionSlotId = newSessionSlot.id
    updateVisitApplication.applicationStatus = IN_PROGRESS
    updateVisitApplication = applicationEntityHelper.save(updateVisitApplication)

    // add new application date to the list of blocked dates for prison
    callAddPrisonExcludeDate(webTestClient, roleVisitSchedulerHttpHeaders, prisonCode, updateVisitApplication.sessionSlot.slotDate, actionedBy = "STAFF_USER")

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, updateVisitApplication.reference)

    // Then
    responseSpec.expectStatus().isEqualTo(UNPROCESSABLE_CONTENT.value())

    val validationErrorResponse = getValidationErrorResponse(responseSpec)
    assertThat(validationErrorResponse.validationErrors.size).isEqualTo(1)
    assertThat(validationErrorResponse.validationErrors).contains(APPLICATION_INVALID_VISIT_DATE_BLOCKED)
  }

  @Test
  fun `when public application is being updated but the original visit date is blocked booking then booking is successful`() {
    // Given
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(prisonerId, VisitBalancesDto(remainingVo = 5, remainingPvo = 5))

    var visit1 = visitEntityHelper.create(
      sessionTemplate = sessionTemplateDefault,
      prisonerId = prisonerId,
      slotDate = startDate,
      visitStatus = VisitStatus.BOOKED,
      userType = UserType.PUBLIC,
      prisonCode = prisonCode,
    )
    visitEntityHelper.createContact(visit = visit1, name = "Jane Doe", phone = "01234 098765")
    visit1 = visitEntityHelper.save(visit1)

    val newSessionSlot = sessionSlotEntityHelper.create(
      sessionTemplateReference = sessionTemplateDefault.reference,
      prisonId = visit1.prisonId,
      slotDate = visit1.sessionSlot.slotDate.plusDays(7),
    )

    // create application to update visit 1
    var updateVisitApplication = applicationEntityHelper.create(visit1, UserType.PUBLIC)
    updateVisitApplication.visitId = visit1.id
    updateVisitApplication.sessionSlot = newSessionSlot
    updateVisitApplication.sessionSlotId = newSessionSlot.id
    updateVisitApplication.applicationStatus = IN_PROGRESS
    updateVisitApplication = applicationEntityHelper.save(updateVisitApplication)

    // add original visit date (not the new application date) to the list of blocked dates for prison
    callAddPrisonExcludeDate(webTestClient, roleVisitSchedulerHttpHeaders, prisonCode, visit1.sessionSlot.slotDate, actionedBy = "STAFF_USER")

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, updateVisitApplication.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when staff application is being updated but the original visit date is blocked booking then booking is successful`() {
    // Given
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(prisonerId, VisitBalancesDto(remainingVo = 5, remainingPvo = 5))

    var visit1 = visitEntityHelper.create(
      sessionTemplate = sessionTemplateDefault,
      prisonerId = prisonerId,
      slotDate = startDate,
      visitStatus = VisitStatus.BOOKED,
      userType = UserType.STAFF,
      prisonCode = prisonCode,
    )
    visitEntityHelper.createContact(visit = visit1, name = "Jane Doe", phone = "01234 098765")
    visit1 = visitEntityHelper.save(visit1)

    val newSessionSlot = sessionSlotEntityHelper.create(
      sessionTemplateReference = sessionTemplateDefault.reference,
      prisonId = visit1.prisonId,
      slotDate = visit1.sessionSlot.slotDate.plusDays(7),
    )

    // create application to update visit 1
    var updateVisitApplication = applicationEntityHelper.create(visit1)
    updateVisitApplication.visitId = visit1.id
    updateVisitApplication.sessionSlot = newSessionSlot
    updateVisitApplication.sessionSlotId = newSessionSlot.id
    updateVisitApplication.applicationStatus = IN_PROGRESS
    updateVisitApplication = applicationEntityHelper.save(updateVisitApplication)

    // add original visit date (not the new application date) to the list of blocked dates for prison
    callAddPrisonExcludeDate(webTestClient, roleVisitSchedulerHttpHeaders, prisonCode, visit1.sessionSlot.slotDate, actionedBy = "STAFF_USER")

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, updateVisitApplication.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when session date for staff application has been blocked after application created then validation fails`() {
    // Given
    val applicationReference = reservedStaffApplication.reference
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(prisonerId, VisitBalancesDto(remainingVo = 5, remainingPvo = 5))

    // add new application date to the list of dates when the particular session is blocked
    callAddSessionTemplateExcludeDate(webTestClient, roleVisitSchedulerHttpHeaders, reservedStaffApplication.sessionSlot.sessionTemplateReference!!, reservedStaffApplication.sessionSlot.slotDate, actionedBy = "STAFF_USER")

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, applicationReference)

    // Then
    responseSpec.expectStatus().isEqualTo(UNPROCESSABLE_CONTENT.value())

    val validationErrorResponse = getValidationErrorResponse(responseSpec)
    assertThat(validationErrorResponse.validationErrors.size).isEqualTo(1)
    assertThat(validationErrorResponse.validationErrors).contains(APPLICATION_INVALID_SESSION_DATE_BLOCKED)
  }

  @Test
  fun `when session date for public application has been blocked after application created then validation fails`() {
    // Given
    val applicationReference = reservedPublicApplication.reference
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(prisonerId, VisitBalancesDto(remainingVo = 5, remainingPvo = 5))

    // add new application date to the list of dates when the particular session is blocked
    callAddSessionTemplateExcludeDate(webTestClient, roleVisitSchedulerHttpHeaders, reservedPublicApplication.sessionSlot.sessionTemplateReference!!, reservedPublicApplication.sessionSlot.slotDate, actionedBy = "STAFF_USER")

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, applicationReference)

    // Then
    responseSpec.expectStatus().isEqualTo(UNPROCESSABLE_CONTENT.value())

    val validationErrorResponse = getValidationErrorResponse(responseSpec)
    assertThat(validationErrorResponse.validationErrors.size).isEqualTo(1)
    assertThat(validationErrorResponse.validationErrors).contains(APPLICATION_INVALID_SESSION_DATE_BLOCKED)
  }

  @Test
  fun `when a different session date has been blocked after staff application created then booking is successful`() {
    // Given
    val applicationReference = reservedStaffApplication.reference
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(prisonerId, VisitBalancesDto(remainingVo = 5, remainingPvo = 5))

    // a different date, not application date added to the list of dates when the particular session is blocked
    callAddSessionTemplateExcludeDate(webTestClient, roleVisitSchedulerHttpHeaders, reservedStaffApplication.sessionSlot.sessionTemplateReference!!, reservedStaffApplication.sessionSlot.slotDate.plusWeeks(1), actionedBy = "STAFF_USER")

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, applicationReference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when a different session date has been blocked after public application created then booking is successful`() {
    // Given
    val applicationReference = reservedPublicApplication.reference
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(prisonerId, VisitBalancesDto(remainingVo = 5, remainingPvo = 5))

    // a different date, not application date to the list of blocked dates for prison
    callAddSessionTemplateExcludeDate(webTestClient, roleVisitSchedulerHttpHeaders, reservedPublicApplication.sessionSlot.sessionTemplateReference!!, reservedPublicApplication.sessionSlot.slotDate.plusWeeks(1), actionedBy = "STAFF_USER")

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, applicationReference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when date blocked for a different session after staff application created then booking is successful`() {
    // Given
    val applicationReference = reservedStaffApplication.reference
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(prisonerId, VisitBalancesDto(remainingVo = 5, remainingPvo = 5))

    val newSessionTemplate = sessionTemplateEntityHelper.create(prisonCode = "DFT", startTime = LocalTime.parse("13:30"), endTime = LocalTime.parse("14:30"))

    // date blocked for a different session
    callAddSessionTemplateExcludeDate(webTestClient, roleVisitSchedulerHttpHeaders, newSessionTemplate.reference, reservedStaffApplication.sessionSlot.slotDate, actionedBy = "STAFF_USER")

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, applicationReference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when date blocked for a different session after public application created then booking is successful`() {
    // Given
    val applicationReference = reservedPublicApplication.reference
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(prisonerId, VisitBalancesDto(remainingVo = 5, remainingPvo = 5))

    val newSessionTemplate = sessionTemplateEntityHelper.create(prisonCode = "DFT", startTime = LocalTime.parse("13:30"), endTime = LocalTime.parse("14:30"))

    // date blocked for a different session
    callAddSessionTemplateExcludeDate(webTestClient, roleVisitSchedulerHttpHeaders, newSessionTemplate.reference, reservedPublicApplication.sessionSlot.slotDate, actionedBy = "STAFF_USER")

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, applicationReference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when staff application is being updated to a session date which is blocked then validation fails`() {
    // Given
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(prisonerId, VisitBalancesDto(remainingVo = 5, remainingPvo = 5))

    var visit1 = visitEntityHelper.create(
      sessionTemplate = sessionTemplateDefault,
      prisonerId = prisonerId,
      slotDate = startDate,
      visitStatus = VisitStatus.BOOKED,
      userType = UserType.STAFF,
      prisonCode = prisonCode,
    )
    visitEntityHelper.createContact(visit = visit1, name = "Jane Doe", phone = "01234 098765")
    visit1 = visitEntityHelper.save(visit1)

    val newSessionSlot = sessionSlotEntityHelper.create(
      sessionTemplateReference = sessionTemplateDefault.reference,
      prisonId = visit1.prisonId,
      slotDate = visit1.sessionSlot.slotDate.plusDays(7),
    )

    // create application to update visit 1
    var updateVisitApplication = applicationEntityHelper.create(visit1)
    updateVisitApplication.visitId = visit1.id
    updateVisitApplication.sessionSlot = newSessionSlot
    updateVisitApplication.sessionSlotId = newSessionSlot.id
    updateVisitApplication.applicationStatus = IN_PROGRESS
    updateVisitApplication = applicationEntityHelper.save(updateVisitApplication)

    // add new application date to the list of dates when the particular session is blocked
    callAddSessionTemplateExcludeDate(webTestClient, roleVisitSchedulerHttpHeaders, updateVisitApplication.sessionSlot.sessionTemplateReference!!, updateVisitApplication.sessionSlot.slotDate, actionedBy = "STAFF_USER")

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, updateVisitApplication.reference)

    // Then
    responseSpec.expectStatus().isEqualTo(UNPROCESSABLE_CONTENT.value())

    val validationErrorResponse = getValidationErrorResponse(responseSpec)
    assertThat(validationErrorResponse.validationErrors.size).isEqualTo(1)
    assertThat(validationErrorResponse.validationErrors).contains(APPLICATION_INVALID_SESSION_DATE_BLOCKED)
  }

  @Test
  fun `when public application is being updated to a session date which is blocked then validation fails`() {
    // Given
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(prisonerId, VisitBalancesDto(remainingVo = 5, remainingPvo = 5))

    var visit1 = visitEntityHelper.create(
      sessionTemplate = sessionTemplateDefault,
      prisonerId = prisonerId,
      slotDate = startDate,
      visitStatus = VisitStatus.BOOKED,
      userType = UserType.PUBLIC,
      prisonCode = prisonCode,
    )
    visitEntityHelper.createContact(visit = visit1, name = "Jane Doe", phone = "01234 098765")
    visit1 = visitEntityHelper.save(visit1)

    val newSessionSlot = sessionSlotEntityHelper.create(
      sessionTemplateReference = sessionTemplateDefault.reference,
      prisonId = visit1.prisonId,
      slotDate = visit1.sessionSlot.slotDate.plusDays(7),
    )

    // create application to update visit 1
    var updateVisitApplication = applicationEntityHelper.create(visit1, UserType.PUBLIC)
    updateVisitApplication.visitId = visit1.id
    updateVisitApplication.sessionSlot = newSessionSlot
    updateVisitApplication.sessionSlotId = newSessionSlot.id
    updateVisitApplication.applicationStatus = IN_PROGRESS
    updateVisitApplication = applicationEntityHelper.save(updateVisitApplication)

    // add new application date to the list of dates when the particular session is blocked
    callAddSessionTemplateExcludeDate(webTestClient, roleVisitSchedulerHttpHeaders, updateVisitApplication.sessionSlot.sessionTemplateReference!!, updateVisitApplication.sessionSlot.slotDate, actionedBy = "STAFF_USER")

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, updateVisitApplication.reference)

    // Then
    responseSpec.expectStatus().isEqualTo(UNPROCESSABLE_CONTENT.value())

    val validationErrorResponse = getValidationErrorResponse(responseSpec)
    assertThat(validationErrorResponse.validationErrors.size).isEqualTo(1)
    assertThat(validationErrorResponse.validationErrors).contains(APPLICATION_INVALID_SESSION_DATE_BLOCKED)
  }

  @Test
  fun `when public application is being updated but the original visit date is blocked for the session then booking is successful`() {
    // Given
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(prisonerId, VisitBalancesDto(remainingVo = 5, remainingPvo = 5))

    var visit1 = visitEntityHelper.create(
      sessionTemplate = sessionTemplateDefault,
      prisonerId = prisonerId,
      slotDate = startDate,
      visitStatus = VisitStatus.BOOKED,
      userType = UserType.PUBLIC,
      prisonCode = prisonCode,
    )
    visitEntityHelper.createContact(visit = visit1, name = "Jane Doe", phone = "01234 098765")
    visit1 = visitEntityHelper.save(visit1)

    val newSessionSlot = sessionSlotEntityHelper.create(
      sessionTemplateReference = sessionTemplateDefault.reference,
      prisonId = visit1.prisonId,
      slotDate = visit1.sessionSlot.slotDate.plusDays(7),
    )

    // create application to update visit 1
    var updateVisitApplication = applicationEntityHelper.create(visit1, UserType.PUBLIC)
    updateVisitApplication.visitId = visit1.id
    updateVisitApplication.sessionSlot = newSessionSlot
    updateVisitApplication.sessionSlotId = newSessionSlot.id
    updateVisitApplication.applicationStatus = IN_PROGRESS
    updateVisitApplication = applicationEntityHelper.save(updateVisitApplication)

    // add original visit date (not the new application date) to the list of blocked dates for session
    callAddSessionTemplateExcludeDate(webTestClient, roleVisitSchedulerHttpHeaders, visit1.sessionSlot.sessionTemplateReference!!, visit1.sessionSlot.slotDate, actionedBy = "STAFF_USER")

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, updateVisitApplication.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  @Test
  fun `when staff application is being updated but the original visit date is blocked for the session then booking is successful`() {
    // Given
    prisonOffenderSearchMockServer.stubGetPrisonerByString(prisonerId, prisonCode)
    nonAssociationsApiMockServer.stubGetPrisonerNonAssociationEmpty(prisonerId)
    prisonApiMockServer.stubGetPrisonerHousingLocation(prisonerId, "$prisonCode-C-1-C001")
    prisonApiMockServer.stubGetVisitBalances(prisonerId, VisitBalancesDto(remainingVo = 5, remainingPvo = 5))

    var visit1 = visitEntityHelper.create(
      sessionTemplate = sessionTemplateDefault,
      prisonerId = prisonerId,
      slotDate = startDate,
      visitStatus = VisitStatus.BOOKED,
      userType = UserType.STAFF,
      prisonCode = prisonCode,
    )
    visitEntityHelper.createContact(visit = visit1, name = "Jane Doe", phone = "01234 098765")
    visit1 = visitEntityHelper.save(visit1)

    val newSessionSlot = sessionSlotEntityHelper.create(
      sessionTemplateReference = sessionTemplateDefault.reference,
      prisonId = visit1.prisonId,
      slotDate = visit1.sessionSlot.slotDate.plusDays(7),
    )

    // create application to update visit 1
    var updateVisitApplication = applicationEntityHelper.create(visit1)
    updateVisitApplication.visitId = visit1.id
    updateVisitApplication.sessionSlot = newSessionSlot
    updateVisitApplication.sessionSlotId = newSessionSlot.id
    updateVisitApplication.applicationStatus = IN_PROGRESS
    updateVisitApplication = applicationEntityHelper.save(updateVisitApplication)

    // add original visit date (not the new application date) to the list of blocked dates for session
    callAddSessionTemplateExcludeDate(webTestClient, roleVisitSchedulerHttpHeaders, visit1.sessionSlot.sessionTemplateReference!!, visit1.sessionSlot.slotDate, actionedBy = "STAFF_USER")

    // When
    val responseSpec = callVisitBook(webTestClient, roleVisitSchedulerHttpHeaders, updateVisitApplication.reference)

    // Then
    responseSpec.expectStatus().isOk
  }

  fun getValidationErrorResponse(responseSpec: WebTestClient.ResponseSpec): ApplicationValidationErrorResponse = objectMapper.readValue(responseSpec.expectBody().returnResult().responseBody, ApplicationValidationErrorResponse::class.java)

  private fun createApplication(
    prisonerId: String,
    prisonCode: String,
    applicationDate: LocalDate,
    userType: UserType,
    visitOrderRestrictionType: SessionTemplateVisitOrderRestrictionType = SessionTemplateVisitOrderRestrictionType.VO_PVO,
  ): Application {
    val sessionTemplate = sessionTemplateEntityHelper.create(prisonCode = prisonCode, dayOfWeek = applicationDate.dayOfWeek, visitOrderRestrictionType = visitOrderRestrictionType)

    var application = applicationEntityHelper.create(
      prisonerId = prisonerId,
      prisonCode = prisonCode,
      sessionTemplate = sessionTemplate,
      applicationStatus = IN_PROGRESS,
      userType = userType,
      slotDate = applicationDate,
    )
    applicationEntityHelper.createContact(application = application, name = "Jane Doe", phone = "01234 098765", email = "email@example.com")
    applicationEntityHelper.createVisitor(application = application, nomisPersonId = 321L, visitContact = true)
    applicationEntityHelper.createSupport(application = application, description = "Some Text")
    application = applicationEntityHelper.save(application)
    return application
  }

  private fun createVisit(
    prisonerId: String,
    prisonCode: String,
    visitDate: LocalDate,
    visitStatus: VisitStatus,
    visitOrderRestrictionType: SessionTemplateVisitOrderRestrictionType = SessionTemplateVisitOrderRestrictionType.VO_PVO,
    visitSubStatus: VisitSubStatus = when (visitStatus) {
      VisitStatus.BOOKED -> VisitSubStatus.AUTO_APPROVED
      VisitStatus.CANCELLED -> VisitSubStatus.CANCELLED
      VisitStatus.COMPLETED -> VisitSubStatus.CONDUCTED
    },
  ): Visit {
    val sessionTemplate = sessionTemplateEntityHelper.create(prisonCode = prisonCode, dayOfWeek = visitDate.dayOfWeek, visitOrderRestrictionType = visitOrderRestrictionType)

    val visit = visitEntityHelper.create(
      sessionTemplate = sessionTemplate,
      prisonerId = prisonerId,
      slotDate = visitDate,
      visitStatus = visitStatus,
      visitSubStatus = visitSubStatus,
      prisonCode = prisonCode,
    )

    visitEntityHelper.createContact(visit = visit, name = "Jane Doe", phone = "01234 098765")
    return visitEntityHelper.save(visit)
  }
}
