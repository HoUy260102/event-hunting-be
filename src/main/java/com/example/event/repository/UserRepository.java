package com.example.event.repository;

import com.example.event.entity.User;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<User, String>, JpaSpecificationExecutor<User> {
    @Query("""
                SELECT DISTINCT u FROM User u
                LEFT JOIN FETCH u.avatar a
                LEFT JOIN FETCH u.role r
                LEFT JOIN FETCH r.permissions
                WHERE u.email = :email
            """)
    User findUserByEmail(@Param("email") String email);
    @Query("SELECT u FROM User u " +
            "LEFT JOIN FETCH u.avatar a " +
            "LEFT JOIN FETCH u.role r " +
            "LEFT JOIN FETCH r.permissions " +
            "WHERE u.id = :id")
    User findUserByIdWithDetails(@Param("id") String id);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "3000"))
    @Query("SELECT u FROM User u WHERE u.email = :email")
    User findUserByEmailForUpdate(@Param("email") String email);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "3000"))
    @Query("SELECT u FROM User u " +
            "LEFT JOIN FETCH u.avatar a " +
            "LEFT JOIN FETCH u.role r " +
            "WHERE u.id = :id")
    User findUserByIdForUpdate(@Param("id") String id);
    @Query("SELECT u FROM User u " +
            "LEFT JOIN FETCH u.avatar a " +
            "WHERE u.id = :id")
    User findUserByIdWithAvatar(@Param("id") String id);
    User findUserById(String id);
    boolean existsUserByEmail(String email);
    boolean existsUserByEmailAndIdNot(String email, String id);
    boolean existsUserById(String id);
}
