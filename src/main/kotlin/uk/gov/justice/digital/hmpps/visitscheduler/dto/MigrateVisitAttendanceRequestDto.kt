package uk.gov.justice.digital.hmpps.visitscheduler.dto

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.Valid
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.OutcomeStatus
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitSubStatus

@Schema(description = "Historical NOMIS attendance for an existing social visit")
data class MigrateVisitAttendanceRequestDto(
  val nomisVisitId: Long,
  val visitSubStatus: VisitSubStatus,
  val outcomeStatus: OutcomeStatus,
  val visitors: List<MigrateVisitorAttendanceDto> = emptyList(),
  @field:Valid
  val attendanceDetails: MigrateAttendanceDetailsDto? = null,
)

data class MigrateVisitorAttendanceDto(
  val nomisPersonId: Long,
  val attended: Boolean? = null,
)

data class MigrateAttendanceDetailsDto(
  @field:Valid
  val search: VisitSearchDto? = null,
)
