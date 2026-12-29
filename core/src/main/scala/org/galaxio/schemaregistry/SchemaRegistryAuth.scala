package org.galaxio.schemaregistry

/** How the plugin authenticates to the registry. */
enum SchemaRegistryAuth {
  case BasicAuth(username: String, password: String)

  override def toString: String =
    this match {
      case BasicAuth(username, _) => s"BasicAuth($username,***)"
    }
}
