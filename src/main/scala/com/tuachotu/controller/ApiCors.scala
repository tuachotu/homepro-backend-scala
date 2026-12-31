package com.tuachotu.controller

import akka.http.scaladsl.model.{ContentTypes, HttpEntity, StatusCodes}
import akka.http.scaladsl.model.headers.HttpOrigin
import akka.http.scaladsl.server.{RejectionHandler, Route}
import akka.http.scaladsl.server.Directives._
import ch.megard.akka.http.cors.scaladsl.CorsDirectives.cors
import ch.megard.akka.http.cors.scaladsl.CorsRejection
import ch.megard.akka.http.cors.scaladsl.model.HttpOriginMatcher
import ch.megard.akka.http.cors.scaladsl.settings.CorsSettings

private[controller] object ApiCors {
  private val settings = CorsSettings.defaultSettings
    .withAllowedOrigins(HttpOriginMatcher(
      HttpOrigin("http://localhost:3000"),
      HttpOrigin("https://home-owners.tech"),
      HttpOrigin("https://home-pro.tech")
    ))
    .withAllowCredentials(true)

  private val rejected = RejectionHandler.newBuilder()
    .handle { case _: CorsRejection =>
      complete(StatusCodes.Forbidden,
        HttpEntity(ContentTypes.`application/json`, """{"error":"CORS request denied"}"""))
    }.result()

  def apply(inner: => Route): Route =
    handleRejections(rejected) { cors(settings) { inner } }
}
