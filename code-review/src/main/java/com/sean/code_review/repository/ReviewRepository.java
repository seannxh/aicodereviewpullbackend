package com.sean.code_review.repository;

import com.sean.code_review.model.entity.Review;
import com.sean.code_review.model.entity.ReviewStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ReviewRepository extends JpaRepository<Review, String> {

    List<Review> findTop200ByOrderByCreatedAtDesc();

    List<Review> findByStatusIn(Collection<ReviewStatus> statuses);

    Optional<Review> findFirstByRepoFullNameAndPrNumberAndHeadShaAndStatusIn(
            String repoFullName, Integer prNumber, String headSha, Collection<ReviewStatus> statuses);

    /** Every repository that has been reviewed, in alphabetical order. */
    @Query("select distinct r.repoFullName from Review r order by r.repoFullName")
    List<String> findRepositoryNames();

    long countByCreatedAtAfter(Instant since);

    boolean existsByRepoFullNameAndPrNumberAndHeadShaAndStatusNot(
            String repoFullName, Integer prNumber, String headSha, ReviewStatus status);
}
