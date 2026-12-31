package com.tuachotu.util
import com.typesafe.config.{Config, ConfigFactory}

object ConfigUtil {
  private val config: Config = ConfigFactory.load() // Automatically loads `application.conf`

  // Validate before binding HTTP and before constructing either S3 client.
  lazy val photoBucket: String = checkedPhotoBucket(config)

  private[tuachotu] def checkedPhotoBucket(settings: Config): String = {
    val expected = settings.getString("aws.s3.environment") match {
      case "local" => "homepro-photos-dev-us-east-1"
      case "prod" => "homepro-photos-east-1"
      case _ => throw new IllegalArgumentException("HOME_PRO_ENV must be local or prod")
    }
    val bucket = settings.getString("aws.s3.bucket")
    require(bucket == expected, s"Set HOME_PRO_S3_BUCKET to $expected for this environment")
    bucket
  }

  /** Get a string value from the config */
  def getString(path: String, default: String = ""): String =
    if (config.hasPath(path)) config.getString(path) else default

  /** Get an integer value from the config */
  def getInt(path: String, default: Int = 0): Int =
    if (config.hasPath(path)) config.getInt(path) else default

  /** Get a long value from the config */
  def getLong(path: String, default: Long = 0L): Long =
    if (config.hasPath(path)) config.getLong(path) else default

  /** Get a boolean value from the config */
  def getBoolean(path: String, default: Boolean = false): Boolean =
    if (config.hasPath(path)) config.getBoolean(path) else default

  /** Get a nested configuration object */
  def getConfig(path: String): Config =
    config.getConfig(path)

  def getBlockAsString(path: String): String = {
    if (config.hasPath(path)) {
      config.getConfig(path).root().render()
    } else {
      throw new IllegalArgumentException(s"Path '$path' not found in the configuration")
    }
  }
}