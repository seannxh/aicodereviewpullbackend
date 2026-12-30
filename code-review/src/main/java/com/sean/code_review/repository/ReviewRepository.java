package com.sean.code_review.repository;

import com.sean.code_review.model.entity.Review;
import com.sean.code_review.model.entity.ReviewStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ReviewRepository extends JpaRepository<Review, String> {

    List<Review> findTop200ByOrderByCreatedAtDesc();

    List<Review> findByStatus(ReviewStatus status);

    Optional<Review> findFirstByStatusOrderByCreatedAtAsc(ReviewStatus status);

    /** Takes a waiting review. Returns 0 when another worker or server already has it. */
    @Transactional
    @Modifying
    @Query("update Review r set r.status = com.sean.code_review.model.entity.ReviewStatus.PROCESSING, "
            + "r.leaseUntil = :until where r.id = :id and r.status = com.sean.code_review.model.entity.ReviewStatus.PENDING")
    int claim(String id, Instant until);

    /** Allows the one paid call. Returns 0 when it was already made, or the review is no longer running. */
    @Transactional
    @Modifying
    @Query("update Review r set r.modelCalledAt = :now where r.id = :id and r.modelCalledAt is null "
            + "and r.status = com.sean.code_review.model.entity.ReviewStatus.PROCESSING")
    int allowPaidCall(String id, Instant now);

    @Transactional
    @Modifying
    @Query("update Review r set r.leaseUntil = :until where r.id in :ids "
            + "and r.status = com.sean.code_review.model.entity.ReviewStatus.PROCESSING")
    int extendLease(Collection<String> ids, Instant until);

    /** Puts a review whose server went away back in line. Returns 0 when that server turned out to be alive. */
    @Transactional
    @Modifying
    @Query("update Review r set r.status = com.sean.code_review.model.entity.ReviewStatus.PENDING, r.leaseUntil = null "
            + "where r.id = :id and r.leaseUntil < :now "
            + "and r.status = com.sean.code_review.model.entity.ReviewStatus.PROCESSING")
    int putBack(String id, Instant now);

    /** Lets a finished review give up its place, so a new review of the same commit can be asked for. */
    @Modifying
    @Query("update Review r set r.activeKey = null where r.activeKey = :key "
            + "and r.status = com.sean.code_review.model.entity.ReviewStatus.COMPLETE")
    int releaseFinished(String key);

    Optional<Review> findFirstByRepoFullNameAndPrNumberAndHeadShaAndStatusIn(
            String repoFullName, Integer prNumber, String headSha, Collection<ReviewStatus> statuses);

    /** Every repository that has been reviewed, in alphabetical order. */
    @Query("select distinct r.repoFullName from Review r order by r.repoFullName")
    List<String> findRepositoryNames();

    /** Skipped pull requests cost nothing, so they don't count. */
    @Query("select count(r) from Review r where r.createdAt > :since and (r.skipped is null or r.skipped = false)")
    long countStartedAfter(Instant since);

    Optional<Review> findFirstByActiveKey(String activeKey);

    @Modifying
    @Query("delete from Review r where r.activeKey = :key and r.skipped = true")
    int deleteSkipped(String key);

    boolean existsByRepoFullNameAndPrNumberAndHeadShaAndStatusNot(
            String repoFullName, Integer prNumber, String headSha, ReviewStatus status);
}
