// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.prompt;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * What changed between two versions of the same prompt, in a form a reviewer can read.
 * <p>
 * Text fields get a line diff (longest common subsequence, so moved blocks show as remove-and-add
 * rather than a confusing interleave). Variables are compared by name. The two checksums are
 * included so a reviewer can tie what they read to what they later promote.
 */
public record PromptDiff(String promptId,
                         int fromVersion,
                         int toVersion,
                         String fromChecksum,
                         String toChecksum,
                         List<Line> systemPrompt,
                         List<Line> userTemplate,
                         Set<String> variablesAdded,
                         Set<String> variablesRemoved,
                         Set<String> variablesChanged,
                         boolean settingsChanged) {

    public enum Op { SAME, ADDED, REMOVED }

    public record Line(Op op, String text) {
    }

    public static PromptDiff between(PromptVersion from, PromptVersion to) {
        if (!from.promptId().equals(to.promptId())) {
            throw new IllegalArgumentException("Diff is between versions of one prompt");
        }
        PromptDefinition a = from.definition();
        PromptDefinition b = to.definition();

        Map<String, VariableSpec> before = byName(a.variables());
        Map<String, VariableSpec> after = byName(b.variables());
        Set<String> added = new TreeSet<>(after.keySet());
        added.removeAll(before.keySet());
        Set<String> removed = new TreeSet<>(before.keySet());
        removed.removeAll(after.keySet());
        Set<String> changed = new TreeSet<>();
        for (String name : before.keySet()) {
            if (after.containsKey(name) && !before.get(name).equals(after.get(name))) {
                changed.add(name);
            }
        }

        return new PromptDiff(from.promptId(), from.version(), to.version(), from.checksum(), to.checksum(),
                lines(a.systemPrompt(), b.systemPrompt()), lines(a.userTemplate(), b.userTemplate()),
                Collections.unmodifiableSet(added), Collections.unmodifiableSet(removed),
                Collections.unmodifiableSet(changed), !Objects.equals(a.settings(), b.settings()));
    }

    public boolean identical() {
        return fromChecksum.equals(toChecksum);
    }

    private static Map<String, VariableSpec> byName(VariableSchema schema) {
        return schema.variables().stream().collect(Collectors.toMap(VariableSpec::name, Function.identity()));
    }

    static List<Line> lines(String before, String after) {
        String[] a = before.isEmpty() ? new String[0] : before.split("\n", -1);
        String[] b = after.isEmpty() ? new String[0] : after.split("\n", -1);

        // Classic LCS table. Templates are capped at 32k characters, so the table stays small.
        int[][] lcs = new int[a.length + 1][b.length + 1];
        for (int i = a.length - 1; i >= 0; i--) {
            for (int j = b.length - 1; j >= 0; j--) {
                lcs[i][j] = a[i].equals(b[j]) ? lcs[i + 1][j + 1] + 1 : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
            }
        }

        List<Line> out = new ArrayList<>();
        int i = 0;
        int j = 0;
        while (i < a.length && j < b.length) {
            if (a[i].equals(b[j])) {
                out.add(new Line(Op.SAME, a[i]));
                i++;
                j++;
            } else if (lcs[i + 1][j] >= lcs[i][j + 1]) {
                out.add(new Line(Op.REMOVED, a[i++]));
            } else {
                out.add(new Line(Op.ADDED, b[j++]));
            }
        }
        while (i < a.length) {
            out.add(new Line(Op.REMOVED, a[i++]));
        }
        while (j < b.length) {
            out.add(new Line(Op.ADDED, b[j++]));
        }
        return List.copyOf(out);
    }
}
