// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.eval.retrieval;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * A fixed, versioned question set for {@link RetrievalHarness} (14.2). Each group has one canonical question
 * (what the cache would hold), paraphrases that must be treated as the same question, and distractors that
 * share words with it but ask something else. Synthetic text only. Published files are immutable and pinned in
 * {@code retrieval/CHECKSUMS.sha256}; a change is a new version.
 */
public record RetrievalQuestionSet(String name, int version, List<Group> groups) {

    public record Group(String id, String canonical, List<String> paraphrases, List<String> distractors) {
        public Group {
            paraphrases = List.copyOf(paraphrases);
            distractors = distractors == null ? List.of() : List.copyOf(distractors);
            if (canonical == null || canonical.isBlank() || paraphrases.isEmpty()) {
                throw new IllegalArgumentException("group " + id + " needs a canonical question and a paraphrase");
            }
        }
    }

    public RetrievalQuestionSet {
        groups = List.copyOf(groups);
        if (groups.size() < 2) {
            throw new IllegalArgumentException("ranking needs at least two groups");
        }
        Set<String> ids = new HashSet<>();
        Set<String> texts = new HashSet<>();
        for (Group g : groups) {
            if (!ids.add(g.id())) {
                throw new IllegalArgumentException("duplicate group " + g.id());
            }
            for (String t : concat(g)) {
                if (!texts.add(t)) {
                    throw new IllegalArgumentException("text appears twice in the set: group " + g.id());
                }
            }
        }
    }

    private static List<String> concat(Group g) {
        List<String> all = new java.util.ArrayList<>();
        all.add(g.canonical());
        all.addAll(g.paraphrases());
        all.addAll(g.distractors());
        return all;
    }

    public static RetrievalQuestionSet load(String resource) {
        try (InputStream in = RetrievalQuestionSet.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalArgumentException("no resource " + resource);
            }
            return new ObjectMapper().readValue(in, RetrievalQuestionSet.class);
        } catch (IOException e) {
            throw new IllegalStateException("cannot read " + resource, e);
        }
    }
}
