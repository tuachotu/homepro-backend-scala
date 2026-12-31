package com.tuachotu.repository

import com.tuachotu.db.DatabaseConnection
import com.tuachotu.model.db.User
import com.tuachotu.util.LoggerUtil
import com.tuachotu.util.LoggerUtil.getLogger

import java.util.UUID
import java.sql.Timestamp
import scala.concurrent.{ExecutionContext, Future}

class UserRepository(implicit ec: ExecutionContext) {
  implicit val clazz: Class[?] = classOf[UserRepository]

  def findAll(): Future[List[User]] = {
    val sql = """
      SELECT id, firebase_uid, name, email, phone_number, profile, 
             created_by, last_modified_by, created_at, last_modified_at, deleted_at
      FROM users 
      WHERE deleted_at IS NULL
      ORDER BY created_at DESC
    """
    
    DatabaseConnection.executeQuery(sql)(User.fromResultSet)
  }

  def findById(id: UUID): Future[Option[User]] = {
    val sql = """
      SELECT id, firebase_uid, name, email, phone_number, profile, 
             created_by, last_modified_by, created_at, last_modified_at, deleted_at
      FROM users 
      WHERE id = ? AND deleted_at IS NULL
    """
    
    DatabaseConnection.executeQuerySingle(sql, id)(User.fromResultSet)
  }

  def findByFirebaseId(firebaseUid: String): Future[Option[User]] = {
    val sql = """
      SELECT id, firebase_uid, name, email, phone_number, profile, 
             created_by, last_modified_by, created_at, last_modified_at, deleted_at
      FROM users 
      WHERE firebase_uid = ? AND deleted_at IS NULL
    """
    
    DatabaseConnection.executeQuerySingle(sql, firebaseUid)(User.fromResultSet)
  }

  def findByEmail(email: String): Future[Option[User]] = {
    val sql = """
      SELECT id, firebase_uid, name, email, phone_number, profile, 
             created_by, last_modified_by, created_at, last_modified_at, deleted_at
      FROM users 
      WHERE email = ? AND deleted_at IS NULL
    """
    
    DatabaseConnection.executeQuerySingle(sql, email)(User.fromResultSet)
  }

  def create(user: User): Future[Int] = {
    val sql = """
      INSERT INTO users (id, firebase_uid, name, email, phone_number, profile, 
                        created_by, last_modified_by, created_at, last_modified_at)
      VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
    """
    
    val now = new Timestamp(System.currentTimeMillis())
    
    DatabaseConnection.executeUpdate(
      sql,
      user.id,
      user.firebaseUid,
      user.name.orNull,
      user.email.orNull,
      user.phoneNumber.orNull,
      user.profile.orNull,
      user.createdBy.orNull,
      user.lastModifiedBy.orNull,
      now,
      now
    ).map { rowsAffected =>
      LoggerUtil.info("User created", "userId", user.id, "rowsAffected", rowsAffected)
      rowsAffected
    }
  }

  def update(user: User): Future[Int] = {
    val sql = """
      UPDATE users 
      SET firebase_uid = ?, name = ?, email = ?, phone_number = ?, profile = ?, 
          last_modified_by = ?, last_modified_at = ?
      WHERE id = ? AND deleted_at IS NULL
    """
    
    val now = new Timestamp(System.currentTimeMillis())
    
    DatabaseConnection.executeUpdate(
      sql,
      user.firebaseUid,
      user.name.orNull,
      user.email.orNull,
      user.phoneNumber.orNull,
      user.profile.orNull,
      user.lastModifiedBy.orNull,
      now,
      user.id
    ).map { rowsAffected =>
      LoggerUtil.info("User updated", "userId", user.id, "rowsAffected", rowsAffected)
      rowsAffected
    }
  }

  def softDelete(id: UUID, deletedBy: String): Future[Int] = {
    val sql = """
      UPDATE users 
      SET deleted_at = ?, last_modified_by = ?, last_modified_at = ?
      WHERE id = ? AND deleted_at IS NULL
    """
    
    val now = new Timestamp(System.currentTimeMillis())
    
    DatabaseConnection.executeUpdate(sql, now, deletedBy, now, id).map { rowsAffected =>
      LoggerUtil.info("User soft deleted", "userId", id, "deletedBy", deletedBy, "rowsAffected", rowsAffected)
      rowsAffected
    }
  }

  def hardDelete(id: UUID): Future[Int] = {
    val sql = "DELETE FROM users WHERE id = ?"
    
    DatabaseConnection.executeUpdate(sql, id).map { rowsAffected =>
      LoggerUtil.info("User hard deleted", "userId", id, "rowsAffected", rowsAffected)
      rowsAffected
    }
  }

  def page(role: Option[String], limit: Int, offset: Long): Future[List[(User, Seq[String])]] =
    DatabaseConnection.executeQuery("""
      SELECT u.*, ARRAY(
        SELECT r.name FROM user_roles ur JOIN roles r ON r.id = ur.role_id
        WHERE ur.user_id = u.id AND ur.deleted_at IS NULL AND r.deleted_at IS NULL
        ORDER BY r.name
      ) AS active_roles
      FROM users u WHERE u.deleted_at IS NULL
      AND (?::text IS NULL OR EXISTS (
        SELECT 1 FROM user_roles ur JOIN roles r ON r.id = ur.role_id
        WHERE ur.user_id = u.id AND ur.deleted_at IS NULL AND r.deleted_at IS NULL
        AND r.name = ?))
      ORDER BY u.created_at DESC, u.id LIMIT ? OFFSET ?
    """, role.orNull, role.orNull, limit, offset) { rs =>
      val names = rs.getArray("active_roles")
      try User.fromResultSet(rs) -> names.getArray.asInstanceOf[Array[String]].toList
      finally names.free()
    }

  def registerHomeowner(user: User): Future[Boolean] =
    DatabaseConnection.lockedUpdate("firebase:" + user.firebaseUid, """
      WITH created AS (
        INSERT INTO users (id, firebase_uid, name, email, phone_number, created_by,
                           last_modified_by, created_at, last_modified_at)
        SELECT ?::uuid, ?, ?, ?, ?, ?, ?, now(), now()
        WHERE NOT EXISTS (SELECT 1 FROM users WHERE firebase_uid = ?
          OR (email IS NOT NULL AND lower(email) = lower(?))
          OR (phone_number IS NOT NULL AND phone_number = ?))
        RETURNING id
      )
      INSERT INTO user_roles (user_id, role_id, created_at)
      SELECT id, (SELECT id FROM roles WHERE name = 'HO' AND deleted_at IS NULL), now()
      FROM created
    """, user.id, user.firebaseUid, user.name.orNull, user.email.orNull,
      user.phoneNumber.orNull, user.createdBy.orNull, user.lastModifiedBy.orNull,
      user.firebaseUid, user.email.orNull, user.phoneNumber.orNull).map(_ == 1)
      .recover { case e: java.sql.SQLException if e.getSQLState == "23505" => false }
}
