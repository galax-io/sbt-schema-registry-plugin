package org.galaxio.avro

import io.confluent.kafka.schemaregistry.client.rest.exceptions.RestClientException

/** Tells a registry failure that repeats on every attempt from one that may pass. */
private[avro] object RegistryFailure {

  private val TooManyRequests = 429
  private val MaxCauseDepth   = 16

  /** Whether the registry answered with a 4xx other than 429. Confluent's client may wrap its exception, so the causes are
    * searched too. Everything else, such as a dropped connection, a 429 or a 5xx, may pass on a later attempt.
    */
  def isPermanent(error: Throwable): Boolean =
    Iterator.iterate(error)(_.getCause).takeWhile(_ != null).take(MaxCauseDepth).exists {
      case answer: RestClientException => isPermanentStatus(answer.getStatus)
      case _                           => false
    }

  private def isPermanentStatus(status: Int): Boolean =
    status >= 400 && status < 500 && status != TooManyRequests
}
