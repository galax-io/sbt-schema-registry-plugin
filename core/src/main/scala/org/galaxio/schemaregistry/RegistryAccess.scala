package org.galaxio.schemaregistry

import org.galaxio.schemaregistry.confluent.{ClientSettings, ConfluentRegistry}

import scala.concurrent.duration.*

/** How a build reaches the registry it looks after. */
final case class RegistryAccess(
    urls: Seq[String],
    timeout: FiniteDuration,
    auth: Option[SchemaRegistryAuth],
    properties: Map[String, String],
    retries: Int,
) {

  override def toString: String =
    s"RegistryAccess(${urls.map(ClientSettings.masked)},$timeout,$auth,${ClientSettings.shown(properties)},$retries)"
}

object RegistryAccess {

  /** The registry behind the settings, each of them checked before the first request. */
  def opened(access: RegistryAccess): Either[String, AdministeredRegistry] =
    for {
      _        <- Download.connection(access.urls, access.retries, access.timeout, needsAddress = true)
      settings <- ClientSettings.from(access.urls, access.auth, access.properties, access.timeout)
      client   <- ConfluentRegistry.opened(settings)
    } yield RetryingAdministeredRegistry(client, access.retries, access.timeout, Timer.system)
}
