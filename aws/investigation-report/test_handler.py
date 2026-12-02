import io
import json
from pathlib import Path
import unittest
from unittest.mock import Mock, patch

from handler import lambda_handler, process

BUCKET = "synthetic-ledgerpulse"
INCOMING = "reports/incoming"
OUTGOING = "report-manifests"
WORKSPACE = "synthetic_training"
RESOLUTION = "11111111-1111-1111-1111-111111111111"
KEY = f"{INCOMING}/{WORKSPACE}/{RESOLUTION}.json"


class Duplicate(Exception):
    response = {"ResponseMetadata": {"HTTPStatusCode": 412}}


class Storage:
    def __init__(self, report):
        self.report = report
        self.reads = []
        self.outputs = {}

    def get_object(self, **request):
        self.reads.append(request)
        return {"Body": io.BytesIO(json.dumps(self.report).encode())}

    def put_object(self, **request):
        assert request["IfNoneMatch"] == "*"
        assert request["ServerSideEncryption"] == "AES256"
        if request["Key"] in self.outputs:
            raise Duplicate()
        self.outputs[request["Key"]] = json.loads(request["Body"])


def notification(key=KEY, version="s3-v1", bucket=BUCKET):
    return {"Records": [{"eventSource": "aws:s3", "eventName": "ObjectCreated:Put",
                         "s3": {"bucket": {"name": bucket},
                                "object": {"key": key.replace("/", "%2F"), "versionId": version, "size": 220}}}]}


class ReportHandlerTest(unittest.TestCase):
    def setUp(self):
        self.report = {"schemaVersion": 1, "workspace": WORKSPACE, "caseId": RESOLUTION,
                       "resolutionId": RESOLUTION, "runId": 2, "resultId": 3,
                       "discrepancy": "REFUND_MISMATCH", "simulationVersion": "f" * 64,
                       "action": "REVERSE_DUPLICATE_REFUND", "mismatchAmount": 25,
                       "evidenceIds": ["ORDER:1", "PAYMENT:2", "REFUND:3"],
                       "verifiedOutcome": {"classification": "MATCHED", "currency": "USD",
                                           "ordered": 25, "paid": 25, "refunded": 25, "settled": 25, "netCaptured": 0},
                       "audit": [{"status": status, "actor": actor, "at": "2025-01-01T18:21:00Z"}
                                 for status, actor in [("SUBMITTED", "analyst"), ("APPROVED", "manager"),
                                                       ("EXECUTED", "manager")]]}
        self.store = Storage(self.report)

    def invoke(self, event):
        return process(event, self.store, BUCKET, INCOMING, OUTGOING)

    def test_lambda_entrypoint_uses_environment_and_s3_client(self):
        sdk = Mock()
        sdk.client.return_value = self.store
        with patch.dict("sys.modules", {"boto3": sdk}), patch.dict("os.environ", {
            "REPORT_BUCKET": BUCKET, "INPUT_PREFIX": INCOMING, "OUTPUT_PREFIX": OUTGOING,
        }):
            self.assertEqual(lambda_handler(notification(), None), {"created": 1})
        sdk.client.assert_called_once_with("s3")

    def test_version_is_pinned_and_duplicate_does_not_create_output(self):
        self.assertEqual(self.invoke(notification()), {"created": 1})
        self.assertEqual(self.invoke(notification()), {"created": 0})
        self.assertEqual(self.store.reads[0], {"Bucket": BUCKET, "Key": KEY, "VersionId": "s3-v1"})
        manifest = next(iter(self.store.outputs.values()))
        self.assertEqual(manifest["resolutionId"], RESOLUTION)
        self.assertEqual(manifest["outcome"], "MATCHED")
        self.assertEqual(len(manifest["sha256"]), 64)
        self.assertEqual(self.invoke(notification(version="s3-v2")), {"created": 1})
        self.assertEqual(len(self.store.outputs), 2)

    def test_ignores_foreign_buckets_and_output_prefix(self):
        self.assertEqual(self.invoke(notification(bucket="foreign")), {"created": 0})
        self.assertEqual(self.invoke(notification(key=OUTGOING + "/file.json")), {"created": 0})
        self.assertFalse(self.store.reads)
        template = (Path(__file__).parent.parent / "template.yaml").read_text(encoding="utf-8")
        self.assertIn("Value: !Sub '${InputPrefix}/'", template)
        self.assertIn("OUTPUT_PREFIX: report-manifests", template)
        self.assertIn("(?!report-manifests", template)

    def test_rejects_unversioned_and_mismatched_or_incomplete_reports(self):
        with self.assertRaisesRegex(ValueError, "Versioned"):
            self.invoke(notification(version=None))
        self.report["workspace"] = "public"
        with self.assertRaisesRegex(ValueError, "unverified"):
            self.invoke(notification())
        self.report["workspace"] = WORKSPACE
        self.report["audit"] = []
        with self.assertRaisesRegex(ValueError, "unverified"):
            self.invoke(notification())
        self.assertFalse(self.store.outputs)
