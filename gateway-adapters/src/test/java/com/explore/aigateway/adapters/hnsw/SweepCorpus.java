// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.hnsw;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * A deterministic generator of short banking-operations requests: the corpus the HNSW sweep indexes.
 * <p>
 * <b>This corpus is synthetic.</b> There is no production traffic in this repository, so requests are
 * rendered from a fixed set of templates with random slot values (accounts, merchants, dates,
 * amounts). Every merchant, bank and desk is invented. What is real is the embedding: the texts are
 * embedded by the actual embedding model, so the geometry (tight clusters of paraphrases, long tails
 * of one-off questions) is that of real text from this kind of source. What is not real is the
 * distribution: production traffic would have its own mix of repetition and novelty, and recall at
 * its operating point could differ. The report says so.
 * <p>
 * Two kinds of query are drawn. A <i>paraphrase</i> re-renders a stored request in a different
 * phrasing with the same slot values: its nearest neighbour is the original, the situation in which
 * a semantic cache should hit. A <i>fresh</i> query is a new draw: most of its neighbours are
 * similar but not equivalent, the situation in which it should miss.
 */
final class SweepCorpus {

    record Item(String text, int intent, int variant, Map<String, String> slots) {
    }

    /**
     * A query, the corpus item it paraphrases (or -1 for a fresh draw), and what it actually asks: its
     * intent and slot values. Two requests are the same question exactly when both match.
     */
    record Query(String text, int sourceIndex, int intent, Map<String, String> slots) {
    }

    static String intentName(int intent) {
        return INTENTS.get(intent).name();
    }

    static int intentCount() {
        return INTENTS.size();
    }

    /** The same question: same intent, same slot values, in whatever phrasing. */
    static boolean sameQuestion(Item stored, Query query) {
        return stored.intent() == query.intent() && stored.slots().equals(query.slots());
    }

    private record Intent(String name, int weight, List<String> variants) {
    }

    private static final String[] MONTHS = {"January", "February", "March", "April", "May", "June", "July",
            "August", "September", "October", "November", "December"};
    private static final String[] CCY = {"EUR", "USD", "GBP", "INR", "JPY", "CHF", "AUD", "CAD"};
    private static final String[] STATUS = {"unmatched", "duplicate", "late", "amount-mismatch", "missing-leg",
            "unconfirmed"};
    private static final String[] FIRST = {"Harbor Lane", "Blue Fern", "Granite", "Maple Court", "Copper Kettle",
            "Lantern", "Willow Creek", "Summit", "Cedar Row", "Coral Bay"};
    private static final String[] SECOND = {"Grocers", "Pharmacy", "Outfitters", "Cafe", "Hardware", "Books",
            "Electronics", "Travel"};
    private static final String[] DESKS = {"treasury desk one", "treasury desk two", "treasury desk three",
            "treasury desk four", "card operations", "trade finance", "payments hub", "custody operations",
            "securities settlement", "fx desk", "retail operations", "corporate cash management",
            "collateral management", "loan servicing", "remittances", "merchant acquiring", "clearing operations",
            "investment operations", "wealth operations", "reference data", "regulatory reporting",
            "client money", "derivatives operations", "back office north"};
    private static final String[] DAYS = {"5", "10", "15", "30", "60", "90"};
    private static final String[] NOTES = {
            "The settlement batch failed again and nobody was told.",
            "Reconciliation completed ahead of schedule with no breaks.",
            "The counterparty confirmed the corrected amount this morning.",
            "We keep receiving duplicate files from the same sender.",
            "The new matching rules reduced manual work noticeably.",
            "Month-end close was stressful because of late statements.",
            "Great turnaround from the clearing team on the urgent request.",
            "The nostro statement arrived with the wrong value date again.",
            "No issues to report on today's card settlement run.",
            "The escalation was ignored for three days.",
            "Auto-match rate improved after the reference data fix.",
            "Several breaks remain open and the owner is on leave.",
            "The client thanked us for the quick resolution.",
            "Another timeout in the payment gateway during the peak window.",
            "Statement formats changed without notice and broke the loader.",
            "All exceptions were cleared before the cut-off.",
            "The vendor still has not explained the missing file.",
            "Smooth handover between the day and night teams.",
            "We were charged twice for the same settlement fee.",
            "The dashboard is clear and the team is on top of the queue.",
            "Reports from the custodian are consistently late.",
            "The fix was deployed without any impact to settlements.",
            "A very large break appeared overnight and needs review.",
            "Training on the new matching tool went well.",
            "Unexplained differences keep appearing on the suspense account.",
            "The audit sample passed with no findings.",
            "The weekend run was delayed by an upstream outage.",
            "Positive feedback from the regulator on the reporting pack.",
            "The reconciliation tool crashed twice during the morning run.",
            "Calm day, all feeds arrived on time."};

    private static final List<Intent> INTENTS = List.of(
            new Intent("break-summary", 6, List.of(
                    "Summarise the {status} items on account {acct} for {date}.",
                    "Give me a short summary of {status} entries for account {acct} on {date}.",
                    "What {status} items does account {acct} have as of {date}? Keep it brief.")),
            new Intent("merchant-settlements", 6, List.of(
                    "Summarise unmatched card settlements for {merchant} in {month}.",
                    "Which card settlements for {merchant} are still unmatched in {month}? Summarise.",
                    "Give a summary of unreconciled card settlements for {merchant} during {month}.")),
            new Intent("variance-explain", 5, List.of(
                    "Explain the variance of {amount} {ccy} between the ledger and the statement for account {acct}.",
                    "Why does account {acct} show a {amount} {ccy} difference between ledger and statement?",
                    "Account {acct} is off by {amount} {ccy} against the statement; what could explain it?")),
            new Intent("failed-files", 4, List.of(
                    "List the payment files from {bank} that failed validation on {date}.",
                    "Which payment files from {bank} were rejected on {date} and why?",
                    "Summarise rejected payment files from {bank} for {date}.")),
            new Intent("counterparty-note", 4, List.of(
                    "Draft a short message to {bank} about the missing leg on trade {trade}.",
                    "Write a brief note to {bank} regarding the unmatched leg of trade {trade}.",
                    "Compose a concise query for {bank} on trade {trade}, whose second leg has not arrived.")),
            new Intent("exception-queue", 5, List.of(
                    "Summarise the exception queue for {desk}, items older than {days} days.",
                    "What is in the exception queue for {desk} that is older than {days} days?",
                    "Give me an overview of exceptions at {desk} open for more than {days} days.")),
            new Intent("fx-tolerance", 3, List.of(
                    "Summarise {ccy} to {ccy2} conversions that exceeded tolerance on {date}.",
                    "Which {ccy}/{ccy2} conversions breached the rate tolerance on {date}?",
                    "List {ccy} to {ccy2} trades outside the allowed rate band on {date}.")),
            new Intent("liquidity", 3, List.of(
                    "Summarise the overnight liquidity position for {desk} on {date}.",
                    "What was the overnight liquidity position at {desk} on {date}?",
                    "Give me the overnight liquidity summary for {desk} for {date}.")),
            new Intent("chargebacks", 4, List.of(
                    "Summarise chargebacks received for {merchant} in {month}.",
                    "What chargebacks did {merchant} receive during {month}?",
                    "Give a brief overview of {month} chargebacks for {merchant}.")),
            new Intent("duplicates", 4, List.of(
                    "Were there duplicate payments of {amount} {ccy} to {merchant}?",
                    "Check whether {merchant} was paid {amount} {ccy} twice.",
                    "Is there a duplicate {amount} {ccy} payment for {merchant}?")),
            new Intent("aging", 4, List.of(
                    "Summarise items aged over {days} days on account {acct}.",
                    "Which entries on account {acct} are older than {days} days? Summarise.",
                    "Give a brief summary of items older than {days} days on account {acct}.")),
            new Intent("escalation", 3, List.of(
                    "Summarise breaks that need escalation for {desk} in {month}.",
                    "Which breaks at {desk} should be escalated in {month}?",
                    "List {month} breaks for {desk} that require escalation.")),
            new Intent("sentiment-note", 4, List.of(
                    "Classify the sentiment of: '{note}'",
                    "Is this note positive, negative or neutral: '{note}'?",
                    "What is the sentiment of the following operations note: '{note}'")),
            new Intent("extract-currency", 3, List.of(
                    "Extract the currency code from: 'Wire of {amount} {ccy} received on {date}.'",
                    "Which currency is used in: 'Wire of {amount} {ccy} received on {date}.'?",
                    "Pull out the ISO currency code from this line: 'Wire of {amount} {ccy} received on {date}.'")),
            new Intent("net-balance", 2, List.of(
                    "A ledger shows debits of {debits} and credits of {credits}. What is the net balance?",
                    "Given debits of {debits} and credits of {credits}, what is the net position?",
                    "Debits total {debits} and credits total {credits}; compute the net balance.")),
            new Intent("nostro", 3, List.of(
                    "Summarise the nostro reconciliation with {bank} in {ccy} for {date}.",
                    "How does the {ccy} nostro account at {bank} reconcile for {date}?",
                    "Give a short reconciliation summary for our {ccy} nostro at {bank} on {date}.")),
            new Intent("batch-status", 3, List.of(
                    "Report the status of the settlement batch run by {desk} on {date}.",
                    "Did the {date} settlement batch for {desk} complete successfully?",
                    "What happened to the settlement batch of {desk} on {date}?")),
            new Intent("match-rate", 3, List.of(
                    "What was the auto-match rate for {desk} in {month}?",
                    "Summarise the {month} automatic matching performance of {desk}.",
                    "How well did {desk} auto-match items in {month}?")));

    private SweepCorpus() {
    }

    /** {@code n} distinct requests. Distinct by text, so identical vectors cannot make recall ambiguous. */
    static List<Item> corpus(int n, long seed) {
        Random random = new Random(seed);
        List<Item> items = new ArrayList<>(n);
        Set<String> seen = new HashSet<>();
        int totalWeight = INTENTS.stream().mapToInt(Intent::weight).sum();
        long attempts = 0;
        while (items.size() < n) {
            if (++attempts > 200L * n) {
                throw new IllegalStateException("template space exhausted at " + items.size() + " distinct requests");
            }
            Item item = draw(random, pickIntent(random, totalWeight), random.nextInt(3));
            if (seen.add(item.text())) {
                items.add(item);
            }
        }
        return items;
    }

    /** Half paraphrases of stored requests, half fresh draws; none equal to a stored request. */
    static List<Query> queries(List<Item> corpus, int count, long seed) {
        Random random = new Random(seed);
        Set<String> stored = new HashSet<>();
        corpus.forEach(i -> stored.add(i.text()));
        int totalWeight = INTENTS.stream().mapToInt(Intent::weight).sum();
        List<Query> queries = new ArrayList<>(count);
        Set<String> used = new HashSet<>();
        while (queries.size() < count) {
            Query q;
            if (queries.size() % 2 == 0) {
                int source = random.nextInt(corpus.size());
                Item original = corpus.get(source);
                int variant = (original.variant() + 1 + random.nextInt(2)) % 3;
                q = new Query(render(original.intent(), variant, original.slots()), source, original.intent(),
                        original.slots());
            } else {
                Item fresh = draw(random, pickIntent(random, totalWeight), random.nextInt(3));
                q = new Query(fresh.text(), -1, fresh.intent(), fresh.slots());
            }
            if (!stored.contains(q.text()) && used.add(q.text())) {
                queries.add(q);
            }
        }
        return queries;
    }

    private static int pickIntent(Random random, int totalWeight) {
        int roll = random.nextInt(totalWeight);
        for (int i = 0; i < INTENTS.size(); i++) {
            roll -= INTENTS.get(i).weight();
            if (roll < 0) {
                return i;
            }
        }
        throw new IllegalStateException();
    }

    private static Item draw(Random random, int intent, int variant) {
        Map<String, String> slots = new HashMap<>();
        // Alphabetical, so "ccy" is chosen before "ccy2", which must differ from it.
        for (String name : slotNames(INTENTS.get(intent))) {
            slots.put(name, slotValue(name, random, slots));
        }
        return new Item(render(intent, variant, slots), intent, variant, slots);
    }

    private static Set<String> slotNames(Intent intent) {
        Set<String> names = new java.util.TreeSet<>();
        for (String variant : intent.variants()) {
            int at = 0;
            while ((at = variant.indexOf('{', at)) >= 0) {
                int end = variant.indexOf('}', at);
                names.add(variant.substring(at + 1, end));
                at = end;
            }
        }
        return names;
    }

    private static String render(int intent, int variant, Map<String, String> slots) {
        String text = INTENTS.get(intent).variants().get(variant);
        for (Map.Entry<String, String> slot : slots.entrySet()) {
            text = text.replace("{" + slot.getKey() + "}", slot.getValue());
        }
        return text;
    }

    private static String slotValue(String name, Random r, Map<String, String> chosen) {
        return switch (name) {
            case "acct" -> "ACC-" + (1000 + r.nextInt(9000));
            case "date" -> (1 + r.nextInt(28)) + " " + MONTHS[r.nextInt(12)];
            case "month" -> MONTHS[r.nextInt(12)];
            case "merchant" -> FIRST[r.nextInt(FIRST.length)] + " " + SECOND[r.nextInt(SECOND.length)];
            case "ccy" -> CCY[r.nextInt(CCY.length)];
            case "ccy2" -> {
                String other;
                do {
                    other = CCY[r.nextInt(CCY.length)];
                } while (other.equals(chosen.get("ccy")));
                yield other;
            }
            case "amount" -> String.format(Locale.ROOT, "%,.2f", 50 + r.nextInt(2_000_000) / 100.0);
            case "desk" -> DESKS[r.nextInt(DESKS.length)];
            case "bank" -> "Bank " + (100 + r.nextInt(40));
            case "trade" -> "TRD-" + (10000 + r.nextInt(90000));
            case "days" -> DAYS[r.nextInt(DAYS.length)];
            case "status" -> STATUS[r.nextInt(STATUS.length)];
            case "note" -> NOTES[r.nextInt(NOTES.length)];
            case "debits", "credits" -> Integer.toString(100 + r.nextInt(900));
            default -> throw new IllegalStateException("no generator for slot " + name);
        };
    }
}
