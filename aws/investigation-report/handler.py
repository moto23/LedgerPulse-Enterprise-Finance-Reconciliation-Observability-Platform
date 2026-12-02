"""Process versioned synthetic investigation reports from a private S3 prefix."""

from datetime import datetime
from decimal import Decimal
from hashlib import sha256
import json
import os
import re
from urllib.parse import unquote_plus

MAX_BYTES = 32768
WORKSPACE = r"(?:public|synthetic_training|demo_[a-f0-9]{32})"
UUID = r"[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}"
DISCREPANCIES = {
    "REVERSE_DUPLICATE_CAPTURE": "DUPLICATE_PAYMENT",
    "REVERSE_DUPLICATE_REFUND": "REFUND_MISMATCH",
}


def lambda_handler(event, context):
    import boto3

    return process(event, boto3.client("s3"), os.environ["REPORT_BUCKET"],
                   os.environ["INPUT_PREFIX"], os.environ["OUTPUT_PREFIX"])


def process(event, s3, bucket, incoming, outgoing):
    if incoming == outgoing or outgoing.startswith(incoming + "/") or incoming.startswith(outgoing + "/"):
        raise ValueError("Report prefixes must be disjoint")
    pattern = re.compile(re.escape(incoming) + rf"/({WORKSPACE})/({UUID})\.json")
    processed = 0
    for record in event.get("Records", []):
        if record.get("eventSource") != "aws:s3" or not record.get("eventName", "").startswith("ObjectCreated:"):
            continue
        notification = record["s3"]
        source = notification["object"]
        key = unquote_plus(source["key"])
        match = pattern.fullmatch(key)
        if notification["bucket"]["name"] != bucket or not match:
            continue
        version = source.get("versionId")
        if not version or version == "null":
            raise ValueError("Versioned report required")
        if source.get("size", 0) > MAX_BYTES:
            raise ValueError("Report is too large")
        result = s3.get_object(Bucket=bucket, Key=key, VersionId=version)
        with result["Body"] as stream:
            data = stream.read(MAX_BYTES + 1)
        if len(data) > MAX_BYTES:
            raise ValueError("Report is too large")
        report = json.loads(data, parse_float=Decimal)
        workspace, resolution = match.groups()
        validate(report, workspace, resolution)
        manifest = {
            "schemaVersion": 1,
            "workspace": workspace,
            "caseId": report["caseId"],
            "resolutionId": resolution,
            "sourceVersionId": version,
            "sha256": sha256(data).hexdigest(),
            "discrepancy": report["discrepancy"],
            "action": report["action"],
            "outcome": "MATCHED",
        }
        target = f"{outgoing}/{workspace}/{resolution}/{sha256(version.encode()).hexdigest()}.json"
        try:
            s3.put_object(Bucket=bucket, Key=target, IfNoneMatch="*", ServerSideEncryption="AES256",
                          ContentType="application/json", Body=json.dumps(manifest, sort_keys=True).encode())
            processed += 1
        except Exception as error:
            if getattr(error, "response", {}).get("ResponseMetadata", {}).get("HTTPStatusCode") != 412:
                raise
    return {"created": processed}


def validate(report, workspace, resolution):
    if not isinstance(report, dict):
        raise ValueError("Invalid report document")
    audits = report.get("audit")
    evidence = report.get("evidenceIds")
    outcome = report.get("verifiedOutcome")
    action = report.get("action")
    if (report.get("schemaVersion") != 1 or report.get("workspace") != workspace
            or report.get("resolutionId") != resolution or not re.fullmatch(UUID, str(report.get("caseId", "")))
            or not isinstance(action, str) or action not in DISCREPANCIES or report.get("discrepancy") != DISCREPANCIES[action]
            or not re.fullmatch(r"[a-f0-9]{64}", str(report.get("simulationVersion", "")))
            or any(type(report.get(field)) is not int or report[field] <= 0 for field in ("runId", "resultId"))
            or not isinstance(evidence, list) or not 1 <= len(evidence) <= 100
            or not all(isinstance(item, str) and re.fullmatch(r"(ORDER|PAYMENT|REFUND|SETTLEMENT):[0-9]+", item) for item in evidence)
            or not isinstance(outcome, dict) or outcome.get("classification") != "MATCHED"
            or not re.fullmatch(r"[A-Z]{3}", str(outcome.get("currency", "")))
            or not all(money(outcome.get(field)) for field in ("ordered", "paid", "refunded", "settled", "netCaptured"))
            or outcome["paid"] - outcome["refunded"] != outcome["netCaptured"]
            or not money(report.get("mismatchAmount"))
            or not isinstance(audits, list) or len(audits) != 3
            or not all(isinstance(item, dict) and isinstance(item.get("at"), str) and isinstance(item.get("actor"), str)
                       and 0 < len(item["actor"]) <= 64 and timestamp(item["at"]) for item in audits)
            or [item.get("status") for item in audits] != ["SUBMITTED", "APPROVED", "EXECUTED"]
            or audits[0]["actor"] == audits[1]["actor"]):
        raise ValueError("Invalid or unverified investigation report")


def money(value):
    return type(value) in (int, Decimal) and Decimal(value).is_finite() and abs(value) < 10 ** 18


def timestamp(value):
    try:
        return datetime.fromisoformat(value.replace("Z", "+00:00")).utcoffset() is not None
    except ValueError:
        return False
