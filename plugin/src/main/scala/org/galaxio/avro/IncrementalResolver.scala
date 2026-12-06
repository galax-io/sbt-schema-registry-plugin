package org.galaxio.avro

/** The version-number planner of 1.10.4. `schemaRegistryDownload` now works through `CacheManifest` and `CachePlanner`; this
  * object is kept for compatibility and is not deprecated.
  */
object IncrementalResolver {

  def plan(
      manifest: VersionManifest,
      subjects: List[RegistrySubject],
      registryVersions: String => Either[DownloadError, Int],
  ): List[DownloadDecision] =
    subjects.map {
      case s @ RegistrySubject.Pinned(name, version) =>
        manifest.versionOf(name) match {
          case Some(`version`) => DownloadDecision.Skip(name, version)
          case _               => DownloadDecision.Download(s, s"pinned v$version, not cached", Some(version))
        }

      case s @ RegistrySubject.Latest(name) =>
        registryVersions(name) match {
          case Right(v) if manifest.versionOf(name).contains(v) =>
            DownloadDecision.Skip(name, v)
          case Right(v)                                         =>
            val reason = manifest
              .versionOf(name)
              .fold(s"new, registry v$v")(local => s"local v$local → registry v$v")
            DownloadDecision.Download(s, reason, Some(v))
          case Left(_)                                          =>
            DownloadDecision.Download(s, "version check failed, re-downloading")
        }
    }

  def updatedManifest(
      manifest: VersionManifest,
      downloaded: List[(String, Int)],
  ): VersionManifest =
    manifest.updatedAll(downloaded)
}
