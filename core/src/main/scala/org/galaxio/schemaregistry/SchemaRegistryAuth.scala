package org.galaxio.schemaregistry

import org.galaxio.schemaregistry.confluent.ClientSettings

/** How the plugin authenticates to the registry. */
enum SchemaRegistryAuth {
  case BasicAuth(username: String, password: String)

  /** A token the build already has, sent as it is. */
  case BearerToken(token: String)

  /** A token the plugin asks `tokenEndpoint` for with the client credentials of the build. */
  case OAuth(
      tokenEndpoint: String,
      clientId: String,
      clientSecret: String,
      scope: Option[String] = None,
      logicalCluster: Option[String] = None,
      identityPoolId: Option[String] = None,
  )

  override def toString: String =
    this match {
      case BasicAuth(username, _)                           => s"BasicAuth($username,***)"
      case BearerToken(_)                                   => "BearerToken(***)"
      case OAuth(endpoint, client, _, scope, cluster, pool) =>
        s"OAuth(${ClientSettings.shownTokenAddress(endpoint)},$client,***,$scope,$cluster,$pool)"
    }
}
