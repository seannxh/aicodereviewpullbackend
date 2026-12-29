package com.sean.code_review.repository;

import com.sean.code_review.model.entity.ReviewerPause;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ReviewerPauseRepository extends JpaRepository<ReviewerPause, String> {
}
