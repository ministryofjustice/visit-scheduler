package uk.gov.justice.digital.hmpps.visitscheduler.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.MediaType
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.validation.annotation.Validated
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import uk.gov.justice.digital.hmpps.visitscheduler.config.ErrorResponse
import uk.gov.justice.digital.hmpps.visitscheduler.dto.RecordVisitAttendanceDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.VisitDto
import uk.gov.justice.digital.hmpps.visitscheduler.service.VisitAttendanceService

const val VISIT_COMPLETE: String = "/visits/{reference}/complete"

@RestController
@Validated
@Tag(name = "Visit attendance controller")
@RequestMapping(produces = [MediaType.APPLICATION_JSON_VALUE])
class VisitAttendanceController(private val visitAttendanceService: VisitAttendanceService) {
  @PreAuthorize("hasRole('VISIT_SCHEDULER')")
  @PutMapping(VISIT_COMPLETE)
  @Operation(
    summary = "Record visit attendance",
    description = "Complete an approved booking after its scheduled end time or replace attendance for a completed visit. Omitted optional details are cleared. Does not issue visiting-order refunds or publish events.",
    responses = [
      ApiResponse(responseCode = "200", description = "Attendance recorded"),
      ApiResponse(
        responseCode = "400",
        description = "Invalid attendance or visit not eligible for completion",
        content = [Content(schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "401",
        description = "Unauthorized",
        content = [Content(schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "403",
        description = "Incorrect permissions",
        content = [Content(schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "404",
        description = "Visit not found",
        content = [Content(schema = Schema(implementation = ErrorResponse::class))],
      ),
    ],
  )
  fun recordAttendance(
    @Schema(description = "Visit reference", required = true)
    @PathVariable
    reference: String,
    @RequestBody @Valid
    attendance: RecordVisitAttendanceDto,
  ): VisitDto = visitAttendanceService.recordAttendance(reference, attendance)
}
