package org.galaxio.schemaregistry

import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.{Callable, ExecutionException, Executors}
import scala.jdk.CollectionConverters.*

/** Reads several things, at most `parallelism` at once, and starts no new read after one has failed. The answers keep the order
  * of the keys.
  */
private[schemaregistry] object Parallel {

  def traverse[K, E, A](keys: Seq[K], parallelism: Int)(read: K => Either[E, A]): Either[E, Seq[A]] =
    if (keys.isEmpty) Right(Seq.empty)
    else {
      val failed = AtomicReference(Option.empty[E])
      val tasks  = keys.map { key =>
        new Callable[Option[A]] {
          def call(): Option[A] =
            failed.get match {
              case Some(_) => None
              case None    => read(key).fold(error => { failed.compareAndSet(None, Some(error)); None }, Some(_))
            }
        }
      }
      val pool   = Executors.newFixedThreadPool(parallelism.min(keys.size))
      try {
        val answers = pool.invokeAll(tasks.asJava).asScala.toSeq.flatMap(_.get)
        failed.get.toLeft(answers)
      } catch { case broken: ExecutionException => throw broken.getCause }
      finally { val _ = pool.shutdownNow() }
    }
}
