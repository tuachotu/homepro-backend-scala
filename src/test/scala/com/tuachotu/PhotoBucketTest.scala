package com.tuachotu

import com.tuachotu.util.ConfigUtil
import com.typesafe.config.{ConfigFactory, ConfigResolveOptions, ConfigValueFactory}
import scala.util.Try

/** Resolve the actual application defaults without reading the operator's environment. */
object PhotoBucketTest {
  def main(args: Array[String]): Unit = {
    val dev = "homepro-photos-dev-us-east-1"
    val prod = "homepro-photos-east-1"
    val defaults = ConfigFactory.parseResources("application.conf")
    def check(env: Option[String], bucket: Option[String]) = {
      val settings = Seq("HOME_PRO_ENV" -> env, "HOME_PRO_S3_BUCKET" -> bucket)
        .foldLeft(defaults) {
          case (config, (key, Some(value))) => config.withValue(key, ConfigValueFactory.fromAnyRef(value))
          case (config, _) => config
        }.resolve(ConfigResolveOptions.noSystem())
      Try(ConfigUtil.checkedPhotoBucket(settings))
    }
    for (env <- Seq(None, Some("local"))) {
      assert(check(env, Some(dev)).get == dev)
      for (invalid <- Seq(None, Some(""), Some(prod), Some("other")))
        assert(check(env, invalid).failed.get.isInstanceOf[IllegalArgumentException])
    }
    assert(check(Some("prod"), None).get == prod)
    assert(check(Some("prod"), Some(prod)).get == prod)
    assert(check(Some("prod"), Some(dev)).isFailure)
    assert(check(Some("unknown"), Some(prod)).isFailure)
    println("Passed 14 photo bucket configuration checks")
  }
}
