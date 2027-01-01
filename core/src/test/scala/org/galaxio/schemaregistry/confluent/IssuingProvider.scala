package org.galaxio.schemaregistry
package confluent

import io.confluent.kafka.schemaregistry.client.security.bearerauth.BearerAuthCredentialProvider

import java.net.URL

/** A token provider of the client, as `bearer.auth.custom.provider.class` names one: its token is in no setting. */
final class IssuingProvider extends BearerAuthCredentialProvider {
  def configure(configs: java.util.Map[String, ?]): Unit = ()
  def getBearerToken(url: URL): String                   = IssuingProvider.token
}

object IssuingProvider {
  val token = "opaque-issued-token"
}
