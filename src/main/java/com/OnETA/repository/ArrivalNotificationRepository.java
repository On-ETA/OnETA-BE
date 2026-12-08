package com.OnETA.repository;

import com.OnETA.entity.ArrivalNotification;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface ArrivalNotificationRepository extends JpaRepository<ArrivalNotification, Long> {
    @org.springframework.data.jpa.repository.Query("select n from ArrivalNotification n where n.user.id = :userId and n.transitArchived = false")
    List<ArrivalNotification> findAllByUserId(@org.springframework.data.repository.query.Param("userId") Long userId);

    // Current read after acquiring the user lock, even under MySQL REPEATABLE READ.
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select n from ArrivalNotification n where n.user.id = :userId and n.transitArchived = false")
    List<ArrivalNotification> findAllForDuplicateCheckByUserId(
            @org.springframework.data.repository.query.Param("userId") Long userId);
    
    // 첫·막차 스케줄러/발송 완료 처리와 설정 수정이 동일한 사용자 행을 먼저 잠근다.
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("""
            select u from User u where exists (
                select n.id from ArrivalNotification n where n.id = :notificationId and n.user.id = u.id
                and n.scheduleType in (com.OnETA.entity.NotificationScheduleType.FIRST_TRANSIT,
                                       com.OnETA.entity.NotificationScheduleType.LAST_TRANSIT))
            """)
    java.util.Optional<com.OnETA.entity.User> lockTransitOwnerForNotification(
            @org.springframework.data.repository.query.Param("notificationId") Long notificationId);

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("""
            select u from User u where exists (
                select d.id from NotificationDelivery d, ArrivalNotification n
                where d.id = :deliveryId and d.notification.id = n.id and n.user.id = u.id
                and n.scheduleType in (com.OnETA.entity.NotificationScheduleType.FIRST_TRANSIT,
                                       com.OnETA.entity.NotificationScheduleType.LAST_TRANSIT))
            """)
    java.util.Optional<com.OnETA.entity.User> lockTransitOwnerForDelivery(
            @org.springframework.data.repository.query.Param("deliveryId") Long deliveryId);

    // 알림 활성화되어 있는 항목들 조회 (스케줄러 용도)
    @EntityGraph(attributePaths = "reminderOffsetMinutes")
    @org.springframework.data.jpa.repository.Query("select n from ArrivalNotification n where n.isActive = true and n.transitArchived = false")
    List<ArrivalNotification> findAllByIsActiveTrue();
}
