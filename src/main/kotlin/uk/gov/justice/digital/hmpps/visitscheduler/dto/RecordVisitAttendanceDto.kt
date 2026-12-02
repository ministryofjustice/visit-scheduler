package uk.gov.justice.digital.hmpps.visitscheduler.dto

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.OutcomeStatus
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitSubStatus
import java.time.LocalTime

@Schema(description = "Attendance to record for a visit")
data class RecordVisitAttendanceDto(
  @param:Schema(description = "Whether the visit took place", allowableValues = ["CONDUCTED", "NOT_CONDUCTED"], required = true)
  val visitSubStatus: VisitSubStatus,
  @param:Schema(description = "Reason for the visit completion outcome", required = true)
  val outcomeStatus: OutcomeStatus,
  @param:Schema(description = "Username of the staff member recording attendance", required = true)
  @field:NotBlank
  val actionedBy: String,
  @field:Valid
  @param:Schema(description = "Individual visitor attendance; omitted visitors have unrecorded attendance")
  val visitors: List<VisitorAttendanceDto>? = null,
  @field:Valid
  @param:Schema(description = "Optional search details. If provided, both subject and type are required.")
  val search: VisitSearchDto? = null,
  @param:Schema(description = "Actual local start time", type = "string", example = "13:45:00")
  val actualStartTime: LocalTime? = null,
  @param:Schema(description = "Actual local end time", type = "string", example = "14:30:00")
  val actualEndTime: LocalTime? = null,
  @param:Schema(description = "Whether a visiting-order refund is requested")
  val voRefund: Boolean? = null,
)

@Schema(description = "Attendance for an individual visitor on the visit")
data class VisitorAttendanceDto(
  @param:Schema(description = "Identifier for this visitor (Person in NOMIS)", example = "5871791", required = true)
  val nomisPersonId: Long,
  @param:Schema(description = "Whether the visitor attended; null if not recorded", example = "false")
  val attended: Boolean? = null,
)
