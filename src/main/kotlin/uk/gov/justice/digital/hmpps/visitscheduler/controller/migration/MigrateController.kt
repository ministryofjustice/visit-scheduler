package uk.gov.justice.digital.hmpps.visitscheduler.controller.migration

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.validation.annotation.Validated
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import uk.gov.justice.digital.hmpps.visitscheduler.config.ErrorResponse
import uk.gov.justice.digital.hmpps.visitscheduler.dto.MigrateVisitAttendanceRequestDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.MigrateVisitRequestDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.MigratedCancelVisitDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.VisitDto
import uk.gov.justice.digital.hmpps.visitscheduler.service.MigrateVisitAttendanceService
import uk.gov.justice.digital.hmpps.visitscheduler.service.MigrateVisitService

const val MIGRATE_VISITS: String = "/migrate-visits"
const val MIGRATE_CANCEL: String = "$MIGRATE_VISITS/{reference}/cancel"
const val MIGRATE_COMPLETE: String = "$MIGRATE_VISITS/{reference}/complete"

@RestController
@Validated
@Tag(name = "10. Visit migration rest controller")
@RequestMapping(name = "Visit Migration Resource", produces = [MediaType.APPLICATION_JSON_VALUE])
class MigrateController(
  private val migrateVisitService: MigrateVisitService,
  private val migrateVisitAttendanceService: MigrateVisitAttendanceService,
) {

  @PreAuthorize("hasAnyRole('MIGRATE_VISITS', 'MIGRATION_ADMIN')")
  @PostMapping(MIGRATE_VISITS)
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
    summary = "Migrate a visit",
    requestBody = io.swagger.v3.oas.annotations.parameters.RequestBody(
      content = [
        Content(
          mediaType = "application/json",
          schema = Schema(implementation = MigrateVisitRequestDto::class),
        ),
      ],
    ),
    responses = [
      ApiResponse(
        responseCode = "201",
        description = "Visit migrated",
      ),
      ApiResponse(
        responseCode = "400",
        description = "Incorrect request to migrate a visit",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "401",
        description = "Unauthorized to access this endpoint",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "403",
        description = "Incorrect permissions to migrate a visit",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "422",
        description = "Request to migrate a visit too far in the future",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
    ],
  )
  fun migrateVisit(
    @RequestBody @Valid
    migrateVisitRequest: MigrateVisitRequestDto,
  ): String = migrateVisitService.migrateVisit(migrateVisitRequest)

  @PreAuthorize("hasAnyRole('MIGRATE_VISITS', 'MIGRATION_ADMIN')")
  @PutMapping(MIGRATE_CANCEL)
  @ResponseStatus(HttpStatus.OK)
  @Operation(
    summary = "Migrate a cancelled booked visit",
    requestBody = io.swagger.v3.oas.annotations.parameters.RequestBody(
      content = [
        Content(
          mediaType = "application/json",
          schema = Schema(implementation = MigratedCancelVisitDto::class),
        ),
      ],
    ),
    responses = [
      ApiResponse(
        responseCode = "200",
        description = "Cancelled visit migrated",
      ),
      ApiResponse(
        responseCode = "400",
        description = "Incorrect request to cancelled visit migrated",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "401",
        description = "Unauthorized to access this endpoint",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "403",
        description = "Incorrect permissions to cancelled visit migrated",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "404",
        description = "Visit not found",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
    ],
  )
  fun cancelVisit(
    @Schema(description = "reference", example = "v9-d7-ed-7u", required = true)
    @PathVariable
    reference: String,
    @RequestBody @Valid
    cancelVisitDto: MigratedCancelVisitDto,
  ): VisitDto = migrateVisitService.cancelVisit(reference.trim(), cancelVisitDto)

  @PreAuthorize("hasAnyRole('MIGRATE_VISITS', 'MIGRATION_ADMIN')")
  @PutMapping(MIGRATE_COMPLETE)
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(
    summary = "Import historical attendance for an existing social visit",
    description = "Imports or updates attendance, including attendance previously recorded by staff.",
    responses = [
      ApiResponse(responseCode = "204", description = "Attendance imported or updated"),
      ApiResponse(responseCode = "400", description = "Invalid attendance or ineligible visit"),
      ApiResponse(responseCode = "401", description = "Unauthenticated"),
      ApiResponse(responseCode = "403", description = "Insufficient permission"),
      ApiResponse(responseCode = "404", description = "Visit not found"),
    ],
  )
  fun migrateAttendance(
    @PathVariable reference: String,
    @RequestBody @Valid attendance: MigrateVisitAttendanceRequestDto,
  ) = migrateVisitAttendanceService.migrate(reference.trim(), attendance)
}
