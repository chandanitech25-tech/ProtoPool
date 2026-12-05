#!/usr/bin/env python3
"""
Unit tests for ProtoPool's Pandas/NumPy analytics & demand forecasting pipeline.
Verifies sparse INSUFFICIENT_DATA honesty, zero-division capacity safety,
verified-only student rental savings, statistical linear trend + moving average
forecasting on multi-week series, and CSV export formula-injection neutralization.
"""
from __future__ import annotations

import json
import py_compile
import unittest
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
import http_handler
import protopool_analytics as analytics


class TestProtoPoolAnalytics(unittest.TestCase):
    def test_sparse_history_returns_insufficient_data_honestly(self) -> None:
        payload = {
            "generatedDate": "2026-12-04",
            "inventories": [
                {
                    "equipmentId": 1,
                    "equipmentName": "Arduino Uno R3",
                    "categoryName": "Microcontrollers",
                    "workingCapacity": 4,
                    "availableQuantity": 3,
                    "issuedQuantity": 1,
                    "referencePurchasePriceInr": None,
                }
            ],
            "bookings": [
                {
                    "bookingId": 10,
                    "equipmentId": 1,
                    "equipmentName": "Arduino Uno R3",
                    "categoryName": "Microcontrollers",
                    "status": "ISSUED",
                    "requestedQuantity": 1,
                    "rentalDays": 5,
                    "startDate": "2026-12-01",
                    "endDate": "2026-12-06",
                    "rentalSubtotal": 250.0,
                    "refundableDeposit": 500.0,
                    "referencePurchasePriceInr": None,
                }
            ],
            "waitlist": [],
            "maintenance": [{"maintenanceId": 1, "equipmentId": 1, "equipmentName": "Arduino Uno R3", "status": "OPEN", "costInr": 120.0}],
        }

        report = analytics.analyze_payload(payload)
        self.assertEqual("PYTHON_PANDAS_NUMPY", report["summary"]["engineUsed"])
        self.assertEqual(250.0, report["summary"]["estimatedRentalRevenueInr"])
        self.assertEqual(500.0, report["summary"]["refundableDepositsHeldInr"])
        self.assertEqual(120.0, report["summary"]["maintenanceExpenditureInr"])
        self.assertIsNone(report["summary"]["verifiedStudentSavingsInr"])
        self.assertFalse(report["forecast"]["forecastAvailable"])
        self.assertEqual("INSUFFICIENT_DATA", report["forecast"]["status"])
        self.assertEqual([], report["forecast"]["projections"])

    def test_multi_week_history_produces_numpy_forecast_and_verified_savings(self) -> None:
        payload = {
            "generatedDate": "2026-12-04",
            "inventories": [
                {
                    "equipmentId": 2,
                    "equipmentName": "Rigol Bench Oscilloscope",
                    "categoryName": "Laboratory Equipment",
                    "workingCapacity": 2,
                    "availableQuantity": 2,
                    "issuedQuantity": 0,
                    "referencePurchasePriceInr": 28000.0,
                },
                {
                    "equipmentId": 3,
                    "equipmentName": "Zero Capacity Retired Rig",
                    "categoryName": "Sensors",
                    "workingCapacity": 0,
                    "availableQuantity": 0,
                    "issuedQuantity": 0,
                    "referencePurchasePriceInr": None,
                },
            ],
            "bookings": [
                {
                    "bookingId": 1, "equipmentId": 2, "equipmentName": "Rigol Bench Oscilloscope",
                    "categoryName": "Laboratory Equipment", "status": "RETURNED", "requestedQuantity": 1,
                    "rentalDays": 4, "startDate": "2026-10-12", "endDate": "2026-10-16",
                    "rentalSubtotal": 1200.0, "refundableDeposit": 1000.0, "referencePurchasePriceInr": 28000.0,
                },
                {
                    "bookingId": 2, "equipmentId": 2, "equipmentName": "Rigol Bench Oscilloscope",
                    "categoryName": "Laboratory Equipment", "status": "RETURNED", "requestedQuantity": 1,
                    "rentalDays": 6, "startDate": "2026-10-26", "endDate": "2026-11-01",
                    "rentalSubtotal": 1800.0, "refundableDeposit": 1000.0, "referencePurchasePriceInr": 28000.0,
                },
                {
                    "bookingId": 3, "equipmentId": 2, "equipmentName": "Rigol Bench Oscilloscope",
                    "categoryName": "Laboratory Equipment", "status": "ISSUED", "requestedQuantity": 1,
                    "rentalDays": 8, "startDate": "2026-11-09", "endDate": "2026-11-17",
                    "rentalSubtotal": 2400.0, "refundableDeposit": 1000.0, "referencePurchasePriceInr": 28000.0,
                },
                {
                    "bookingId": 4, "equipmentId": 2, "equipmentName": "Rigol Bench Oscilloscope",
                    "categoryName": "Laboratory Equipment", "status": "CONFIRMED", "requestedQuantity": 1,
                    "rentalDays": 10, "startDate": "2026-11-23", "endDate": "2026-12-03",
                    "rentalSubtotal": 3000.0, "refundableDeposit": 1000.0, "referencePurchasePriceInr": 28000.0,
                },
            ],
            "waitlist": [{"waitlistId": 9, "equipmentId": 2, "equipmentName": "Rigol Bench Oscilloscope", "status": "WAITING", "requestedQuantity": 1}],
            "maintenance": [],
        }

        report = analytics.analyze_payload(payload)
        self.assertTrue(report["forecast"]["forecastAvailable"])
        self.assertEqual("AVAILABLE", report["forecast"]["status"])
        self.assertEqual(4, len(report["forecast"]["projections"]))
        self.assertGreater(report["forecast"]["weeklyTrendSlopeUnitDays"], 0.0)
        # 4 * 28000 - (1200 + 1800 + 2400 + 3000) = 112000 - 8400 = 103600
        self.assertEqual(103600.0, report["summary"]["verifiedStudentSavingsInr"])
        self.assertEqual(1, report["summary"]["activeWaitlistCount"])

        # Zero-capacity equipment should report None utilization cleanly without ZeroDivisionError
        zero_cap_rows = [r for r in report["equipmentPerformance"] if r["equipmentId"] == 3]
        self.assertEqual(1, len(zero_cap_rows))
        self.assertIsNone(zero_cap_rows[0]["utilizationPct"])

        # CSV export neutralizes formula cells cleanly
        payload["inventories"][0]["equipmentName"] = "=CMD()"
        csv_report = analytics.render_csv(analytics.analyze_payload(payload))
        self.assertIn("'=CMD()", csv_report)

    def test_http_dispatcher_and_flask_entrypoint_syntax(self) -> None:
        status, headers, body = http_handler.dispatch_request("GET", "/health")
        self.assertEqual(200, status)
        self.assertEqual("application/json; charset=utf-8", headers["Content-Type"])
        self.assertEqual({"status": "ok", "service": "protopool-analytics"}, json.loads(body))

        bad_status, _, bad_body = http_handler.dispatch_request("POST", "/analyze", b"{bad json")
        self.assertEqual(400, bad_status)
        self.assertIn("error", json.loads(bad_body))

        method_status, _, _ = http_handler.dispatch_request("GET", "/analyze")
        self.assertEqual(405, method_status)

        missing_status, _, _ = http_handler.dispatch_request("GET", "/unknown")
        self.assertEqual(404, missing_status)

        valid_payload = json.dumps({
            "generatedDate": "2026-12-04",
            "inventories": [{
                "equipmentId": 1,
                "equipmentName": "Arduino Uno R3",
                "categoryName": "Microcontrollers",
                "workingCapacity": 2,
                "availableQuantity": 2,
                "issuedQuantity": 0,
            }],
            "bookings": [],
            "waitlist": [],
            "maintenance": [],
        }).encode("utf-8")
        ok_status, _, ok_body = http_handler.dispatch_request("POST", "/analyze", valid_payload)
        self.assertEqual(200, ok_status)
        parsed = json.loads(ok_body)
        self.assertEqual("PYTHON_PANDAS_NUMPY", parsed["summary"]["engineUsed"])

        entrypoint_path = Path(__file__).resolve().parent / "main.py"
        py_compile.compile(str(entrypoint_path), doraise=True)


if __name__ == "__main__":
    unittest.main()
