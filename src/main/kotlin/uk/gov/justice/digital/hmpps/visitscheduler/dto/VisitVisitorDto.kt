package uk.gov.justice.digital.hmpps.visitscheduler.dto

import io.swagger.v3.oas.annotations.media.Schema

@Schema(description = "Visitor on a visit response")
data class VisitVisitorDto(
  @param:Schema(description = "Person ID (NOMIS) of the visitor", example = "1234", required = true)
  val nomisPersonId: Long,
  @param:Schema(description = "Whether the visitor is the contact for the visit", example = "true")
  val visitContact: Boolean?,
  @param:Schema(description = "Whether the visitor attended, if recorded", example = "false", accessMode = Schema.AccessMode.READ_ONLY)
  val attended: Boolean? = null,
)
