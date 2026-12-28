package org.galaxio.avro

import sbt.util.Logger

/** Repeats a registry read that may pass on a later attempt, with a growing pause. A permanent answer of the registry, see
  * `RegistryFailure`, and any other error is returned at once.
  */
final case class RetryPolicy(
    maxRetries: Int = 3,
    initialDelayMs: Long = 100,
    backoffMultiplier: Double = 2.0,
) {

  def execute[A](
      op: => Either[DownloadError, A],
      subjectName: String,
      logger: Logger,
  ): Either[DownloadError, A] = {
    var lastResult = op
    var attempt    = 0
    while (attempt < maxRetries && isRetryable(lastResult)) {
      attempt += 1
      lastResult.left.foreach { err =>
        logger.warn(s"Retry $attempt/$maxRetries for $subjectName: ${err.message}")
      }
      Thread.sleep(delayMs(attempt))
      lastResult = op
    }
    lastResult
  }

  /** Exponential backoff delay before the n-th retry (1-based): `initialDelayMs * backoffMultiplier^(attempt-1)`. */
  private[avro] def delayMs(attempt: Int): Long =
    (initialDelayMs * math.pow(backoffMultiplier, attempt - 1)).toLong

  private def isRetryable[A](result: Either[DownloadError, A]): Boolean =
    result match {
      case Left(DownloadError.SchemaFetchFailed(_, error)) => !RegistryFailure.isPermanent(error)
      case Left(DownloadError.SubjectListFailed(error))    => !RegistryFailure.isPermanent(error)
      case _                                               => false
    }
}
