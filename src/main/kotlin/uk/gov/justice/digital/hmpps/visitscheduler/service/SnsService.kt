package uk.gov.justice.digital.hmpps.visitscheduler.service

import com.fasterxml.jackson.annotation.JsonProperty
import com.microsoft.applicationinsights.TelemetryClient
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import tools.jackson.databind.ObjectMapper
import uk.gov.justice.digital.hmpps.visitscheduler.dto.SnsDomainEventPublishDto
import uk.gov.justice.digital.hmpps.visitscheduler.dto.enums.VisitType
import uk.gov.justice.hmpps.sqs.HmppsQueueService
import uk.gov.justice.hmpps.sqs.publish
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.function.Supplier

/**
 * SQS Reference
 * https://github.com/ministryofjustice/hmpps-spring-boot-sqs
 */

@Service
class SnsService(
  private val hmppsQueueService: HmppsQueueService,
  private val telemetryClient: TelemetryClient,
  @param:Qualifier("objectMapper")
  private val objectMapper: ObjectMapper,
  @param:Value("\${feature.events.sns.enabled::true}")
  private val snsEventsEnabled: Boolean,
) {

  companion object {
    const val TOPIC_ID = "domainevents"
    const val EVENT_ZONE_ID = "Europe/London"
    const val EVENT_PRISON_VISIT_VERSION = 1
    const val EVENT_PRISON_VISIT_BOOKED = "prison-visit.booked"
    const val EVENT_PRISON_VISIT_BOOKED_DESC = "Prison Visit Booked"
    const val EVENT_PRISON_VISIT_COMPLETED = "prison-visit.completed"
    const val EVENT_PRISON_VISIT_COMPLETED_DESC = "Prison Visit Completed"
    const val EVENT_PRISON_CHANGED_VISIT = "prison-visit.changed"
    const val EVENT_PRISON_CHANGED_VISIT_DESC = "Prison Visit Changed"
    const val EVENT_PRISON_VISIT_CANCELLED = "prison-visit.cancelled"
    const val EVENT_PRISON_VISIT_CANCELLED_DESC = "Prison Visit Cancelled"
    const val EVENT_PRISON_VISIT_REQUEST_APPROVED = "prison-visit-request.approved"
    const val EVENT_PRISON_VISIT_REQUEST_DESC = "Prison visit request approved"
    val log: Logger = LoggerFactory.getLogger(this::class.java)
  }

  private val domaineventsTopic by lazy { hmppsQueueService.findByTopicId(TOPIC_ID) ?: throw RuntimeException("Topic with name $TOPIC_ID doesn't exist") }
  private val domaineventsTopicClient by lazy { domaineventsTopic.snsClient }

  fun LocalDateTime.toOffsetDateFormat(): String = atZone(ZoneId.of(EVENT_ZONE_ID)).toOffsetDateTime().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

  fun sendVisitBookedEvent(visit: SnsDomainEventPublishDto) {
    publishToDomainEventsTopic(
      visit.reference,
      HMPPSDomainEvent(
        eventType = EVENT_PRISON_VISIT_BOOKED,
        version = EVENT_PRISON_VISIT_VERSION,
        description = EVENT_PRISON_VISIT_BOOKED_DESC,
        occurredAt = visit.createdTimestamp.toOffsetDateFormat(),
        prisonerId = visit.prisonerId,
        additionalInformation = AdditionalInformation(
          reference = visit.reference,
          eventAuditId = visit.eventAuditId,
          visitType = visit.visitType,
        ),
      ),
    )
  }

  fun sendVisitCompletedEvent(visit: SnsDomainEventPublishDto, voRefund: Boolean, isUpdate: Boolean) {
    publishToDomainEventsTopic(
      visit.reference,
      HMPPSDomainEvent(
        eventType = EVENT_PRISON_VISIT_COMPLETED,
        version = EVENT_PRISON_VISIT_VERSION,
        description = EVENT_PRISON_VISIT_COMPLETED_DESC,
        occurredAt = visit.modifiedTimestamp.toOffsetDateFormat(),
        prisonerId = visit.prisonerId,
        additionalInformation = CompletedVisitAdditionalInformation(
          reference = visit.reference,
          eventAuditId = visit.eventAuditId,
          visitType = visit.visitType,
          voRefund = voRefund,
          isUpdate = isUpdate,
        ),
      ),
    )
  }

  fun sendVisitCancelledEvent(visit: SnsDomainEventPublishDto) {
    publishToDomainEventsTopic(
      visit.reference,
      HMPPSDomainEvent(
        eventType = EVENT_PRISON_VISIT_CANCELLED,
        version = EVENT_PRISON_VISIT_VERSION,
        description = EVENT_PRISON_VISIT_CANCELLED_DESC,
        occurredAt = visit.modifiedTimestamp.toOffsetDateFormat(),
        prisonerId = visit.prisonerId,
        additionalInformation = AdditionalInformation(
          reference = visit.reference,
          eventAuditId = visit.eventAuditId,
          visitType = visit.visitType,
        ),
      ),
    )
  }

  private fun publishToDomainEventsTopic(reference: String, payloadEvent: HMPPSDomainEvent<*>) {
    if (!snsEventsEnabled) {
      log.info("Publish to domain events topic Disabled : {payloadEvent}")
      return
    }
    log.debug("Entered : publishToDomainEventsTopic $payloadEvent")

    try {
      val result = domaineventsTopic.publish(
        payloadEvent.eventType,
        objectMapper.writeValueAsString(payloadEvent),
      )

      telemetryClient.trackEvent(
        "${payloadEvent.eventType}-domain-event",
        mapOf("messageId" to result.messageId(), "reference" to reference),
        null,
      )
    } catch (e: Throwable) {
      val message = "Failed (publishToDomainEventsTopic) to publish Event $payloadEvent.eventType to $TOPIC_ID"
      log.error(message, e)
      throw PublishEventException(message, e)
    }
  }

  fun sendChangedVisitBookedEvent(visit: SnsDomainEventPublishDto) {
    publishToDomainEventsTopic(
      visit.reference,
      HMPPSDomainEvent(
        eventType = EVENT_PRISON_CHANGED_VISIT,
        version = EVENT_PRISON_VISIT_VERSION,
        description = EVENT_PRISON_CHANGED_VISIT_DESC,
        occurredAt = visit.createdTimestamp.toOffsetDateFormat(),
        prisonerId = visit.prisonerId,
        additionalInformation = AdditionalInformation(
          reference = visit.reference,
          eventAuditId = visit.eventAuditId,
          visitType = visit.visitType,
        ),
      ),
    )
  }

  fun sendVisitRequestApprovedEvent(details: SnsDomainEventPublishDto) {
    publishToDomainEventsTopic(
      details.reference,
      HMPPSDomainEvent(
        eventType = EVENT_PRISON_VISIT_REQUEST_APPROVED,
        version = EVENT_PRISON_VISIT_VERSION,
        description = EVENT_PRISON_VISIT_REQUEST_DESC,
        occurredAt = details.createdTimestamp.toOffsetDateFormat(),
        prisonerId = details.prisonerId,
        additionalInformation = AdditionalInformation(
          reference = details.reference,
          eventAuditId = details.eventAuditId,
          visitType = details.visitType,
        ),
      ),
    )
  }
}

internal data class AdditionalInformation(
  val reference: String,
  val eventAuditId: Long,
  val visitType: VisitType,
)

internal data class CompletedVisitAdditionalInformation(
  val reference: String,
  val eventAuditId: Long,
  val visitType: VisitType,
  val voRefund: Boolean,
  @get:JsonProperty("isUpdate")
  val isUpdate: Boolean,
)

internal data class HMPPSDomainEvent<T>(
  val eventType: String,
  val version: Int,
  val description: String,
  val occurredAt: String,
  val prisonerId: String,
  val additionalInformation: T,
)

class PublishEventException(message: String? = null, cause: Throwable? = null) :
  RuntimeException(message, cause),
  Supplier<PublishEventException> {
  override fun get(): PublishEventException = PublishEventException(message, cause)
}
