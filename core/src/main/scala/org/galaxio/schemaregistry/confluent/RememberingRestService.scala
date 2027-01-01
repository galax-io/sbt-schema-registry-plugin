package org.galaxio.schemaregistry
package confluent

import io.confluent.kafka.schemaregistry.client.rest.RestService
import io.confluent.kafka.schemaregistry.client.security.bearerauth.BearerAuthCredentialProvider

import java.net.URL
import scala.jdk.CollectionConverters.*

/** Confluent's REST client, which tells `issued` every bearer token that it sends. A token that the client fetched by itself is
  * in no setting of the build, and a registry may repeat it in a refusal.
  */
private[confluent] final class RememberingRestService(urls: Seq[String], issued: String => Unit)
    extends RestService(urls.asJava) {

  override def setBearerAuthCredentialProvider(provider: BearerAuthCredentialProvider): Unit =
    super.setBearerAuthCredentialProvider(new BearerAuthCredentialProvider {
      def configure(configs: java.util.Map[String, ?]): Unit = provider.configure(configs)

      def getBearerToken(url: URL): String = {
        val token = provider.getBearerToken(url)
        Option(token).filter(_.nonEmpty).foreach(issued)
        token
      }

      override def alias(): String                   = provider.alias()
      override def getTargetSchemaRegistry(): String = provider.getTargetSchemaRegistry()
      override def getTargetIdentityPoolId(): String = provider.getTargetIdentityPoolId()
      override def close(): Unit                     = provider.close()
    })
}
