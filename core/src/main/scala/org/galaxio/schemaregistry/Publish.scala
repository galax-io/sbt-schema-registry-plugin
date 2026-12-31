package org.galaxio.schemaregistry

import org.galaxio.schemaregistry.confluent.{ClientSettings, ConfluentParser, ConfluentRegistry}

import scala.concurrent.duration.*
import scala.util.Using

/** What a build asks to publish and how. */
final case class PublishConfig(
    urls: Seq[String],
    registrations: Seq[SchemaRegistration],
    normalize: Boolean,
    timeout: FiniteDuration,
    auth: Option[SchemaRegistryAuth],
    properties: Map[String, String],
    retries: Int,
) {

  override def toString: String = {
    val addresses = urls.map(ClientSettings.masked)
    val shown     = ClientSettings.shown(properties)
    s"PublishConfig($addresses,$registrations,$normalize,$timeout,$auth,$shown,$retries)"
  }
}

/** Publishes to the registry behind the addresses of a configuration. Every setting and every registration is checked before
  * the first request.
  */
object Publish {

  private val Empty = PublicationReport(Seq.empty, Seq("the list of registrations is empty"), Seq.empty)

  def register(config: PublishConfig): Either[String, PublicationReport] = publishing(config)(Publication.register)

  def check(config: PublishConfig): Either[String, PublicationReport] = publishing(config)(Publication.check)

  /** Parses the schemas. The registry is asked only for the references that have a version. */
  def validate(config: PublishConfig): Either[String, PublicationReport] =
    if (config.registrations.isEmpty) Right(Empty)
    else
      for {
        plan     <- PublicationPlan(config.registrations, config.normalize).left.map(_.mkString("\n"))
        registry <- reading(config, needed = plan.exists(_.references.exists(versioned)))
      } yield Using.resource(registry)(Validation(plan, _, ConfluentParser()))

  private val versioned: PlannedReference => Boolean = {
    case PlannedReference.Versioned(_, _, _) => true
    case PlannedReference.Sibling(_, _)      => false
  }

  private def reading(config: PublishConfig, needed: Boolean): Either[String, Registry] =
    if (!needed) Right(Download.Unaddressed)
    else
      for {
        _        <- Download.connection(config.urls, config.retries, config.timeout, needsAddress = true)
        settings <- ClientSettings.from(config.urls, config.auth, config.properties, config.timeout)
        client   <- ConfluentRegistry.opened(settings)
      } yield RetryingRegistry(client, config.retries, config.timeout, Timer.system)

  private def publishing(config: PublishConfig)(
      publish: (Seq[Planned], PublishingRegistry) => PublicationReport,
  ): Either[String, PublicationReport] =
    if (config.registrations.isEmpty) Right(Empty)
    else
      for {
        _        <- Download.connection(config.urls, config.retries, config.timeout, needsAddress = true)
        plan     <- PublicationPlan(config.registrations, config.normalize).left.map(_.mkString("\n"))
        settings <- ClientSettings.from(config.urls, config.auth, config.properties, config.timeout)
        client   <- ConfluentRegistry.opened(settings)
      } yield Using.resource(RetryingPublishingRegistry(client, config.retries, config.timeout, Timer.system))(publish(plan, _))
}
