package com.tuachotu.service

import com.tuachotu.model.db.User
import com.tuachotu.repository.UserRepository
import com.tuachotu.util.InvalidInputException
import java.util.UUID
import java.time.LocalDateTime
import scala.concurrent.{ExecutionContext, Future}

import scala.concurrent.ExecutionContext.Implicits.global

class UserService(userRepository: UserRepository) {

  def userById(id: UUID): Future[Option[User]] =
    userRepository.findById(id)

  def findByFirebaseId(id: String): Future[Option[User]] =
    userRepository.findByFirebaseId(id)

  def page(role: Option[String], limit: Int, offset: Long): Future[List[(User, Seq[String])]] =
    userRepository.page(role, limit, offset)

  def register(uid: String, claims: Map[String, Any], actor: String): Future[Option[User]] = {
    val now = LocalDateTime.now()
    def field(key: String) = claims.get(key).collect { case v: String if v.nonEmpty => v }
    val user = User(UUID.randomUUID(), uid, field("name"), field("email"), field("phone_number"),
      None, Some(actor), Some(actor), now, now, None)
    def tooLong(value: String, limit: Int): Boolean =
      value.codePointCount(0, value.length) > limit || value.contains(0.toChar)
    if (tooLong(uid, 128) || user.name.exists(tooLong(_, 500)) ||
        user.email.exists(tooLong(_, 150)) || user.phoneNumber.exists(tooLong(_, 15)))
      Future.failed(new InvalidInputException("Firebase profile exceeds database limits"))
    else userRepository.registerHomeowner(user).map(created => Option.when(created)(user))
  }
}
