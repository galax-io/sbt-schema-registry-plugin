package org.galaxio.avro

import java.nio.file.Path

/** Decides, per subject, whether the version it names is taken from disk or downloaded. A version is taken from disk only when
  * the cache holds an entry for this registry, subject and version and the file on disk hashes to the recorded SHA-256. The
  * answer is the public `DownloadDecision`; the file system is behind `fileDigest`.
  */
private[avro] object CachePlanner {

  def plan(
      cache: CacheManifest,
      registry: String,
      subjects: List[RegistrySubject],
      targetFolder: Path,
      latestVersion: String => Either[DownloadError, Int],
      fileDigest: Path => FileDigest,
  ): List[DownloadDecision] =
    subjects.map {
      case s @ RegistrySubject.Pinned(name, version) =>
        decide(cache, registry, s, name, version, targetFolder, fileDigest)
      case s @ RegistrySubject.Latest(name)          =>
        latestVersion(name) match {
          case Right(version) => decide(cache, registry, s, name, version, targetFolder, fileDigest)
          case Left(_)        => DownloadDecision.Download(s, "version check failed, re-downloading")
        }
    }

  private def decide(
      cache: CacheManifest,
      registry: String,
      subject: RegistrySubject,
      name: String,
      version: Int,
      targetFolder: Path,
      fileDigest: Path => FileDigest,
  ): DownloadDecision = {
    def download(reason: String) = DownloadDecision.Download(subject, s"v$version: $reason", Some(version))

    cache.entry(registry, name, version) match {
      case None        => download("no verified cache entry")
      case Some(entry) =>
        fileDigest(targetFolder.resolve(entry.file)) match {
          case FileDigest.Missing                            => download(s"cached file ${entry.file} is missing")
          case FileDigest.Unreadable(e)                      => download(s"cached file ${entry.file} could not be read: ${e.getMessage}")
          case FileDigest.Digest(sha) if sha != entry.sha256 =>
            download(s"cached file ${entry.file} does not match its SHA-256")
          case FileDigest.Digest(_)                          => DownloadDecision.Skip(name, version)
        }
    }
  }
}
