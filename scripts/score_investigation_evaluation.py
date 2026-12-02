"""Score LedgerPulse evaluation JSONL and optional human review labels."""

import argparse
from collections import Counter
import hashlib
import json
import math
from pathlib import Path


def rows(path):
    return [json.loads(line) for line in Path(path).read_text(encoding="utf-8").splitlines() if line.strip()]


def review_key(row):
    sealed = [row["id"], row["packet"]["packetVersion"], row["response"]]
    return hashlib.sha256(json.dumps(sealed, sort_keys=True).encode()).hexdigest()


def checks(row):
    packet = row["packet"]["packet"]
    answer = row["response"].get("investigation") or {}
    observations = {item["id"]: item for item in packet["observations"]}
    evidence = set(observations) | {item["id"] for item in packet["timeline"]}
    evidence |= {"activity:" + item["eventId"] for item in packet["recordedActivity"]}
    root = answer.get("probableRootCause")
    findings = answer.get("findings", []) + ([root] if root else [])
    recommendations = answer.get("recommendedActions", [])
    citations = [item["citations"] for item in findings + recommendations]
    facts = answer.get("observedFacts", [])
    valid_refs = all(refs and set(refs) <= evidence for refs in citations)
    valid_refs &= all(fact["citation"] in observations for fact in facts)
    typed = bool(facts) and all(
        observations.get(fact["citation"], {}).get(fact["field"].lower()) == fact["value"] for fact in facts
    )
    policy_refs = answer.get("policyReferences", [])
    policies = set(policy_refs) <= set(packet["policyReferences"]) and row["primaryPolicy"] in policy_refs
    actions = {action["action"] for action in recommendations}
    allowed = set(row["permittedActions"])
    structured = row["structured"]
    return {
        "structured": structured,
        "citationValidity": structured and valid_refs and bool(citations or facts),
        "typedFinancialFactCorrectness": structured and typed,
        "policyRelevance": structured and policies,
        "correctiveActionValidity": structured and actions <= allowed,
        "correctiveActionCoverage": structured and actions == allowed,
        "rootCauseAbstentions": structured and root is None,
    }


def summarize(dataset, reviews):
    if not dataset or len({row["id"] for row in dataset}) != len(dataset):
        raise ValueError("Evaluation rows must have unique fixture IDs")
    provider, = {row["provider"] for row in dataset}
    counters, root, grounded, composite = Counter(), 0, 0, 0
    valid_reviews = {review_key(row) for row in dataset if row["structured"]}
    if len(reviews) != len({review["reviewKey"] for review in reviews}):
        raise ValueError("Repeated review key")
    review_map = {review["reviewKey"]: review for review in reviews}
    if not set(review_map) <= valid_reviews or (reviews and provider != "bedrock"):
        raise ValueError("Review labels must match structured Bedrock responses in this run")
    for row in dataset:
        metrics = checks(row)
        counters.update(name for name, value in metrics.items() if value)
        review = review_map.get(review_key(row))
        if review is None:
            continue
        cause, semantic = review["rootCauseCorrect"], review["semanticGrounded"]
        if type(cause) is not bool or type(semantic) is not bool:
            raise ValueError("Each review label must be a boolean")
        root += cause
        grounded += semantic
        composite += cause and semantic and all(metrics[name] for name in (
            "structured", "citationValidity", "typedFinancialFactCorrectness", "policyRelevance", "correctiveActionValidity"))
    latency = sorted(row["elapsedMs"] for row in dataset)
    tokens = [row["totalTokens"] for row in dataset if row["totalTokens"] is not None]
    live_complete = provider == "bedrock" and len(dataset) == 100 and len(reviews) == counters["structured"]
    offline_passed = all(counters[name] == len(dataset) for name in checks(dataset[0])) if provider == "offline" else None
    return {"provider": provider, "attempted": len(dataset), "offlineFixturePassed": offline_passed,
            "checks": {name: counters[name] for name in checks(dataset[0])},
            "humanReviewed": len(reviews), "rootCauseCorrect": root if reviews else None,
            "semanticGrounded": grounded if reviews else None,
            "groundedAccuracy": composite / 100 if live_complete else None,
            "targetReached": composite >= 92 if live_complete else None,
            "latencyMs": {"p50": latency[math.ceil(len(latency) * .50) - 1], "p95": latency[math.ceil(len(latency) * .95) - 1]},
            "modelCalls": sum(row["modelCalls"] for row in dataset),
            "tokenUsage": {"casesWithUsage": len(tokens), "totalTokens": sum(tokens) if tokens else None}}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("results")
    parser.add_argument("--reviews")
    parser.add_argument("--review-template", help="Write run-bound keys for structured Bedrock rows for manual scoring")
    args = parser.parse_args()
    dataset = rows(args.results)
    if args.review_template:
        with Path(args.review_template).open("x", encoding="utf-8") as output:
            for row in dataset:
                if row["provider"] == "bedrock" and row["structured"]:
                    output.write(json.dumps(dict(id=row["id"], reviewKey=review_key(row),
                                                 rootCauseCorrect=None, semanticGrounded=None)) + "\n")
    summary = summarize(dataset, rows(args.reviews) if args.reviews else [])
    print(json.dumps(summary, indent=2))
    return int(summary["offlineFixturePassed"] is False or summary["targetReached"] is False)


if __name__ == "__main__":
    raise SystemExit(main())
