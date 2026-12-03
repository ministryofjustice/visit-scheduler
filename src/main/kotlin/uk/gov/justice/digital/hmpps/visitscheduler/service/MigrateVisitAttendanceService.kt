package uk.gov.justice.digital.hmpps.visitscheduler.service

import org.springframework.stereotype.Service
import uk.gov.justice.digital.hmpps.visitscheduler.dto.MigrateVisitAttendanceRequestDto

@Service
class MigrateVisitAttendanceService(
  private val store: MigrateVisitAttendanceStoreService,
  private val telemetry: TelemetryClientService,
) {
  fun migrate(reference: String, request: MigrateVisitAttendanceRequestDto) {
    val visit = store.migrate(reference, request)
    telemetry.trackVisitAttendanceMigratedEvent(visit, request.nomisVisitId)
  }
}
