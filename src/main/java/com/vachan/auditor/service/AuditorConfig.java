package com.vachan.auditor.service;

import com.vachan.auditor.engine.AuditEngine;
import com.vachan.auditor.engine.PolicyStore;
import com.vachan.auditor.engine.SemanticClassifier;
import com.vachan.auditor.engine.Tier2Trainer;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Spring bean wiring for PolicyStore, Tier-2 SemanticClassifier, and AuditEngine. */
@Configuration
public class AuditorConfig {
    @Bean
    public PolicyStore policyStore(@Value("${vachan.policy-path:config/policies.yaml}") String policyPath) {
        return new PolicyStore(Path.of(policyPath));
    }

    @Bean
    public SemanticClassifier semanticClassifier(
            @Value("${vachan.artifact-dir:artifacts}") String artifactDir) {
        return Tier2Trainer.loadOrTrain(Path.of(artifactDir));
    }

    @Bean
    public AuditEngine auditEngine(PolicyStore policyStore, SemanticClassifier semanticClassifier) {
        return new AuditEngine(policyStore, semanticClassifier);
    }
}
