package com.sean.code_review.repository;

import com.sean.code_review.model.entity.ReviewerRules;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ReviewerRulesRepository extends JpaRepository<ReviewerRules, String> {
}
