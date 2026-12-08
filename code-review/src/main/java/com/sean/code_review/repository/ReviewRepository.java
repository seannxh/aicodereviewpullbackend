package com.sean.code_review.repository;

import com.sean.code_review.model.entity.Review;
import com.sean.code_review.model.entity.ReviewStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface ReviewRepository extends JpaRepository<Review, String> {

    List<Review> findTop200ByOrderByCreatedAtDesc();

    List<Review> findByStatusIn(Collection<ReviewStatus> statuses);

    long countByCreatedAtAfter(Instant since);

    boolean existsByRepoFullNameAndPrNumberAndHeadShaAndStatusNot(
            String repoFullName, Integer prNumber, String headSha, ReviewStatus status);
}
