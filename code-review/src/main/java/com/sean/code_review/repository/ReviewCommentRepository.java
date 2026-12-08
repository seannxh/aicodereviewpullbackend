package com.sean.code_review.repository;

import com.sean.code_review.model.entity.ReviewComment;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface ReviewCommentRepository extends JpaRepository<ReviewComment, String> {

    List<ReviewComment> findByReviewIdOrderByFilePathAscLineNumberAsc(String reviewId);

    List<ReviewComment> findByReviewIdIn(Collection<String> reviewIds);
}
