package com.tuachotu.repository

import com.tuachotu.db.DatabaseConnection
import com.tuachotu.model.db.{Home, HomeOwner, HomeWithOwnership}
import com.tuachotu.util.LoggerUtil
import com.tuachotu.util.LoggerUtil.Logger

import java.sql.{PreparedStatement, ResultSet, Timestamp}
import java.time.LocalDateTime
import java.util.UUID
import scala.concurrent.{ExecutionContext, Future}
import scala.util.{Try, Using}

class HomeRepository()(implicit ec: ExecutionContext) {
  implicit private val logger: Logger = LoggerUtil.getLogger(getClass)

  def findHomesByUserId(userId: UUID): Future[List[HomeWithOwnership]] = {
    val sql = """
      SELECT
        h.id, h.address, h.name, h.is_primary, h.metadata, h.created_at, h.created_by, h.updated_at, h.updated_by,
        ho.role,
        COALESCE(item_stats.total_items, 0) as total_items,
        COALESCE(photo_stats.total_photos, 0) as total_photos,
        COALESCE(item_stats.emergency_items, 0) as emergency_items,
        COALESCE(note_stats.total_notes, 0) as total_notes
      FROM homes h
      JOIN home_owners ho ON h.id = ho.home_id
      LEFT JOIN (
        SELECT
          home_id,
          COUNT(*) as total_items,
          COUNT(CASE WHEN is_emergency THEN 1 END) as emergency_items
        FROM home_items
        GROUP BY home_id
      ) item_stats ON h.id = item_stats.home_id
      LEFT JOIN (
        SELECT
          home_id,
          COUNT(*) as total_photos
        FROM photos
        WHERE home_id IS NOT NULL
        GROUP BY home_id
      ) photo_stats ON h.id = photo_stats.home_id
      LEFT JOIN (
        SELECT
          COALESCE(n.home_id, hi.home_id) as home_id,
          COUNT(DISTINCT n.id) as total_notes
        FROM notes n
        LEFT JOIN home_items hi ON n.home_item_id = hi.id
        WHERE n.deleted_at IS NULL
        GROUP BY COALESCE(n.home_id, hi.home_id)
      ) note_stats ON h.id = note_stats.home_id
      WHERE ho.user_id = ?
      ORDER BY h.updated_at DESC
    """

    DatabaseConnection.executeQuery(sql, userId)(extractHomeWithOwnership).map { homes =>
      logger.info(s"Found ${homes.length} homes for user ID: $userId")
      homes
    }
  }

  def findHomeById(homeId: UUID): Future[Option[Home]] = {
    val sql = """
      SELECT id, address, name, is_primary, metadata, created_at, created_by, updated_at, updated_by
      FROM homes
      WHERE id = ?
    """

    DatabaseConnection.executeQuerySingle(sql, homeId)(extractHome)
  }

  def createOwnedHome(home: Home, owner: UUID): Future[Boolean] =
    DatabaseConnection.lockedUpdate("home:" + owner, """
      WITH created AS (
        INSERT INTO homes (id, address, name, is_primary, metadata, created_at, created_by, updated_at, updated_by)
        SELECT ?::uuid, ?, ?, ?, ?::jsonb, ?, ?, ?, ?
        WHERE NOT EXISTS (SELECT 1 FROM home_owners WHERE user_id = ?)
        RETURNING id
      )
      INSERT INTO home_owners (home_id, user_id, role, added_at)
      SELECT id, ?, 'owner', now() FROM created
    """, home.id, home.address.orNull, home.name.orNull, home.isPrimary, home.metadata,
      Timestamp.valueOf(home.createdAt), home.createdBy, Timestamp.valueOf(home.updatedAt),
      home.updatedBy.orNull, owner, owner).map(_ == 1)

  def inventoryTargetExists(id: UUID, item: Boolean): Future[Boolean] = {
    val sql = if (item)
      "SELECT 1 FROM home_items i JOIN homes h ON h.id = i.home_id WHERE i.id = ?"
    else "SELECT 1 FROM homes WHERE id = ?"
    DatabaseConnection.executeQuerySingle(sql, id)(_ => true).map(_.isDefined)
  }

  def checkUserHomeAccess(userId: UUID, homeId: UUID): Future[Option[String]] = {
    val sql = """
      SELECT role
      FROM home_owners
      WHERE user_id = ? AND home_id = ?
    """

    DatabaseConnection.executeQuerySingle(sql, userId, homeId)(rs => rs.getString("role")).map { roleOpt =>
      if (roleOpt.isEmpty) {
        logger.warn(s"User $userId does not have access to home $homeId")
      }
      roleOpt
    }
  }

  def deletePhotosByHomeId(homeId: UUID): Future[Unit] = {
    val sql = """
      DELETE FROM photos
      WHERE home_id = ? OR home_item_id IN (
        SELECT id FROM home_items WHERE home_id = ?
      )
    """

    DatabaseConnection.executeUpdate(sql, homeId, homeId).map { rowsAffected =>
      logger.info(s"Deleted $rowsAffected photos for home $homeId")
    }
  }

  def deleteHomeItemsByHomeId(homeId: UUID): Future[Unit] = {
    val sql = """
      DELETE FROM home_items
      WHERE home_id = ?
    """

    DatabaseConnection.executeUpdate(sql, homeId).map { rowsAffected =>
      logger.info(s"Deleted $rowsAffected home items for home $homeId")
    }
  }

  def deleteHomeOwnershipByHomeId(homeId: UUID): Future[Unit] = {
    val sql = """
      DELETE FROM home_owners
      WHERE home_id = ?
    """

    DatabaseConnection.executeUpdate(sql, homeId).map { rowsAffected =>
      logger.info(s"Deleted $rowsAffected home ownership records for home $homeId")
    }
  }

  def deleteHome(homeId: UUID): Future[Unit] = {
    val sql = """
      DELETE FROM homes
      WHERE id = ?
    """

    DatabaseConnection.executeUpdate(sql, homeId).map { rowsAffected =>
      if (rowsAffected == 0) {
        throw new RuntimeException(s"Home $homeId not found")
      }
      logger.info(s"Successfully deleted home $homeId")
    }
  }

  private def extractHome(rs: ResultSet): Home = {
    Home(
      id = rs.getObject("id").asInstanceOf[UUID],
      address = Option(rs.getString("address")),
      name = Option(rs.getString("name")),
      isPrimary = rs.getBoolean("is_primary"),
      metadata = rs.getString("metadata"),
      createdAt = rs.getTimestamp("created_at").toLocalDateTime,
      createdBy = rs.getObject("created_by").asInstanceOf[UUID],
      updatedAt = rs.getTimestamp("updated_at").toLocalDateTime,
      updatedBy = Option(rs.getObject("updated_by")).map(_.asInstanceOf[UUID])
    )
  }

  private def extractHomeWithOwnership(rs: ResultSet): HomeWithOwnership = {
    val home = Home(
      id = rs.getObject("id").asInstanceOf[UUID],
      address = Option(rs.getString("address")),
      name = Option(rs.getString("name")),
      isPrimary = rs.getBoolean("is_primary"),
      metadata = rs.getString("metadata"),
      createdAt = rs.getTimestamp("created_at").toLocalDateTime,
      createdBy = rs.getObject("created_by").asInstanceOf[UUID],
      updatedAt = rs.getTimestamp("updated_at").toLocalDateTime,
      updatedBy = Option(rs.getObject("updated_by")).map(_.asInstanceOf[UUID])
    )

    HomeWithOwnership(
      home = home,
      userRole = rs.getString("role"),
      totalItems = rs.getInt("total_items"),
      totalPhotos = rs.getInt("total_photos"),
      emergencyItems = rs.getInt("emergency_items"),
      totalNotes = rs.getInt("total_notes")
    )
  }
}