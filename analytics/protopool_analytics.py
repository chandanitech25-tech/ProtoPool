#!/usr/bin/env python3
"""
ProtoPool Owner Analytics & Demand Forecasting Engine (Python + Pandas + NumPy).
Reads structured owner booking, inventory, waitlist, maintenance, and COA purchase-reference JSON
from stdin or --input, computes honest operational KPIs, student rental savings (strictly when
reference purchase prices exist), and lightweight weekly demand forecasts with explicit
insufficient-data safeguards (zero fabricated predictions or zero-division crashes).
"""
from __future__ import annotations

import argparse
import csv
import io
import json
import math
import sys
from datetime import date, datetime, timedelta
from pathlib import Path
from typing import Any, Dict, List, Optional

import numpy as np
import pandas as pd


REVENUE_STATUSES = {"CONFIRMED", "ISSUED", "RETURNED"}
UTILIZATION_WINDOW_DAYS = 30
MIN_FORECAST_WEEKS = 4
MIN_FORECAST_BOOKINGS = 3


def safe_round(val: Optional[float], digits: int = 2) -> Optional[float]:
    if val is None or (isinstance(val, float) and (math.isnan(val) or math.isinf(val))):
        return None
    return round(float(val), digits)


def sanitize_csv_cell(val: Any) -> str:
    if val is None:
        return ""
    s = str(val)
    if s and s[0] in ("=", "+", "-", "@", "\t", "\r"):
        return "'" + s
    return s


def analyze_payload(payload: Dict[str, Any]) -> Dict[str, Any]:
    generated_date_str = payload.get("generatedDate") or date.today().isoformat()
    generated_date = date.fromisoformat(generated_date_str[:10])

    inventory_rows = payload.get("inventories", [])
    booking_rows = payload.get("bookings", [])
    waitlist_rows = payload.get("waitlist", [])
    maint_rows = payload.get("maintenance", [])

    inv_df = pd.DataFrame(inventory_rows)
    if inv_df.empty:
        inv_df = pd.DataFrame(columns=[
            "equipmentId", "equipmentName", "categoryName", "workingCapacity",
            "availableQuantity", "issuedQuantity", "referencePurchasePriceInr"
        ])

    book_df = pd.DataFrame(booking_rows)
    if book_df.empty:
        book_df = pd.DataFrame(columns=[
            "bookingId", "equipmentId", "equipmentName", "categoryName", "status",
            "requestedQuantity", "rentalDays", "startDate", "endDate",
            "rentalSubtotal", "refundableDeposit", "referencePurchasePriceInr"
        ])

    wait_df = pd.DataFrame(waitlist_rows)
    if wait_df.empty:
        wait_df = pd.DataFrame(columns=[
            "waitlistId", "equipmentId", "equipmentName", "status", "requestedQuantity"
        ])

    maint_df = pd.DataFrame(maint_rows)
    if maint_df.empty:
        maint_df = pd.DataFrame(columns=[
            "maintenanceId", "equipmentId", "equipmentName", "status", "costInr"
        ])

    # Coerce numeric columns cleanly
    for col in ("workingCapacity", "availableQuantity", "issuedQuantity"):
        if col in inv_df:
            inv_df[col] = pd.to_numeric(inv_df[col], errors="coerce").fillna(0)
    if not book_df.empty:
        for col in ("requestedQuantity", "rentalDays", "rentalSubtotal", "refundableDeposit"):
            book_df[col] = pd.to_numeric(book_df[col], errors="coerce").fillna(0.0)
        book_df["unitDays"] = book_df["requestedQuantity"] * book_df["rentalDays"]
        book_df["startDt"] = pd.to_datetime(book_df["startDate"], errors="coerce")
        book_df["refPurchaseNum"] = pd.to_numeric(book_df["referencePurchasePriceInr"], errors="coerce")
    else:
        book_df["unitDays"] = pd.Series(dtype="float64")
        book_df["startDt"] = pd.Series(dtype="datetime64[ns]")
        book_df["refPurchaseNum"] = pd.Series(dtype="float64")

    if not maint_df.empty:
        maint_df["costInr"] = pd.to_numeric(maint_df["costInr"], errors="coerce").fillna(0.0)

    active_books = book_df[book_df["status"].isin(list(REVENUE_STATUSES))]
    active_custody = book_df[book_df["status"].isin(["CONFIRMED", "ISSUED"])]

    estimated_revenue = float(active_books["rentalSubtotal"].sum()) if not active_books.empty else 0.0
    deposits_tracked = float(active_custody["refundableDeposit"].sum()) if not active_custody.empty else 0.0
    maint_spend = float(maint_df["costInr"].sum()) if not maint_df.empty else 0.0

    total_capacity_days = float(inv_df["workingCapacity"].clip(lower=0).sum()) * UTILIZATION_WINDOW_DAYS
    issued_or_returned = book_df[book_df["status"].isin(["ISSUED", "RETURNED"])]
    total_utilized_unit_days = float(issued_or_returned["unitDays"].sum()) if not issued_or_returned.empty else 0.0
    fleet_util_pct = (
        min(100.0, (total_utilized_unit_days * 100.0) / total_capacity_days)
        if total_capacity_days > 0 else None
    )

    # Verified Student Savings (strictly items with recorded referencePurchasePriceInr)
    if not active_books.empty:
        with_ref = active_books[active_books["refPurchaseNum"].notna() & (active_books["refPurchaseNum"] > 0)]
        items_with_ref_count = int(len(with_ref))
        if items_with_ref_count > 0:
            purchase_equiv = float((with_ref["refPurchaseNum"] * with_ref["requestedQuantity"]).sum())
            rental_paid = float(with_ref["rentalSubtotal"].sum())
            verified_savings = max(0.0, purchase_equiv - rental_paid)
        else:
            verified_savings = None
    else:
        items_with_ref_count = 0
        verified_savings = None

    waiting_only = wait_df[wait_df["status"] == "WAITING"] if not wait_df.empty else wait_df
    notified_only = wait_df[wait_df["status"] == "NOTIFIED"] if not wait_df.empty else wait_df
    converted_only = wait_df[wait_df["status"] == "CONVERTED"] if not wait_df.empty else wait_df

    summary = {
        "engineUsed": "PYTHON_PANDAS_NUMPY",
        "totalListings": int(len(inv_df)),
        "totalBookings": int(len(book_df)),
        "activeAndCompletedBookings": int(len(active_books)),
        "cancelledOrRejectedBookings": int(len(book_df[book_df["status"].isin(["CANCELLED", "REJECTED", "EXPIRED"])])),
        "totalUnitDaysRented": int(round(total_utilized_unit_days)),
        "fleetUtilizationPct": safe_round(fleet_util_pct, 1),
        "estimatedRentalRevenueInr": round(estimated_revenue, 2),
        "refundableDepositsHeldInr": round(deposits_tracked, 2),
        "maintenanceExpenditureInr": round(maint_spend, 2),
        "activeWaitlistCount": int(len(waiting_only) + len(notified_only)),
        "convertedWaitlistCount": int(len(converted_only)),
        "verifiedStudentSavingsInr": safe_round(verified_savings, 2),
        "bookingsWithPurchaseReference": items_with_ref_count,
        "revenueAccountingDisclaimer": (
            "Estimated rental revenue totals rental subtotals across CONFIRMED, ISSUED, and RETURNED bookings. "
            "ProtoPool does not integrate live online payment settlement; refundable deposits are tracked separately."
        ),
        "savingsAccountingNote": (
            f"Computed strictly across {items_with_ref_count} active/completed booking(s) having DB COA purchase price references."
            if items_with_ref_count > 0
            else "No DB purchase reference price recorded on current bookings; savings excluded instead of fabricating retail prices."
        ),
    }

    # Category demand breakdown
    category_rows: List[Dict[str, Any]] = []
    if not inv_df.empty:
        all_cats = sorted(set(inv_df["categoryName"].dropna().tolist()) | set(book_df["categoryName"].dropna().tolist()))
        for cat in all_cats:
            cat_books = active_books[active_books["categoryName"] == cat]
            cat_all = book_df[book_df["categoryName"] == cat]
            cat_inv = inv_df[inv_df["categoryName"] == cat]
            cat_cap = float(cat_inv["workingCapacity"].clip(lower=0).sum()) * UTILIZATION_WINDOW_DAYS
            cat_used = float(cat_books[cat_books["status"].isin(["ISSUED", "RETURNED"])]["unitDays"].sum())
            util = min(100.0, (cat_used * 100.0) / cat_cap) if cat_cap > 0 else None
            category_rows.append({
                "categoryName": cat,
                "listingsCount": int(len(cat_inv)),
                "bookingsCount": int(len(cat_all)),
                "unitDaysRented": int(round(cat_books["unitDays"].sum())) if not cat_books.empty else 0,
                "estimatedRevenueInr": round(float(cat_books["rentalSubtotal"].sum()), 2) if not cat_books.empty else 0.0,
                "utilizationPct": safe_round(util, 1),
            })
        category_rows.sort(key=lambda r: (-r["unitDaysRented"], -r["bookingsCount"], r["categoryName"]))

    # Equipment performance + waitlist demand
    equip_rows: List[Dict[str, Any]] = []
    for _, row in inv_df.iterrows():
        eq_id = int(row["equipmentId"])
        eq_books = book_df[book_df["equipmentId"] == eq_id]
        eq_act = eq_books[eq_books["status"].isin(list(REVENUE_STATUSES))]
        eq_wait = wait_df[wait_df["equipmentId"] == eq_id] if not wait_df.empty else wait_df
        eq_maint = maint_df[maint_df["equipmentId"] == eq_id] if not maint_df.empty else maint_df
        cap_days = max(0.0, float(row["workingCapacity"])) * UTILIZATION_WINDOW_DAYS
        used_days = float(eq_act[eq_act["status"].isin(["ISSUED", "RETURNED"])]["unitDays"].sum()) if not eq_act.empty else 0.0
        util = min(100.0, (used_days * 100.0) / cap_days) if cap_days > 0 else None
        equip_rows.append({
            "equipmentId": eq_id,
            "equipmentName": str(row["equipmentName"]),
            "categoryName": str(row["categoryName"]),
            "workingCapacity": int(row["workingCapacity"]),
            "bookingsCount": int(len(eq_books)),
            "unitDaysRented": int(round(eq_act["unitDays"].sum())) if not eq_act.empty else 0,
            "waitlistCount": int(len(eq_wait[eq_wait["status"].isin(["WAITING", "NOTIFIED"])])) if not eq_wait.empty else 0,
            "utilizationPct": safe_round(util, 1),
            "estimatedRevenueInr": round(float(eq_act["rentalSubtotal"].sum()), 2) if not eq_act.empty else 0.0,
            "maintenanceCostInr": round(float(eq_maint["costInr"].sum()), 2) if not eq_maint.empty else 0.0,
        })
    equip_rows.sort(key=lambda r: (-r["unitDaysRented"], -r["waitlistCount"], r["equipmentName"]))

    # Weekly Demand Series & Lightweight NumPy Forecast
    valid_dates = active_books[active_books["startDt"].notna()].copy()
    history_points: List[Dict[str, Any]] = []
    forecast_points: List[Dict[str, Any]] = []

    if not valid_dates.empty:
        valid_dates["weekStart"] = valid_dates["startDt"].dt.to_period("W-MON").apply(lambda p: p.start_time.date().isoformat())
        grouped = valid_dates.groupby("weekStart", as_index=False).agg(
            bookingsCount=("bookingId", "count"),
            unitDaysDemand=("unitDays", "sum"),
            estimatedRevenueInr=("rentalSubtotal", "sum"),
        ).sort_values("weekStart")
        for _, g in grouped.iterrows():
            history_points.append({
                "periodStart": str(g["weekStart"]),
                "bookingsCount": int(g["bookingsCount"]),
                "unitDaysDemand": round(float(g["unitDaysDemand"]), 1),
                "estimatedRevenueInr": round(float(g["estimatedRevenueInr"]), 2),
            })

    distinct_weeks = len(history_points)
    total_active_count = int(len(active_books))

    if distinct_weeks >= MIN_FORECAST_WEEKS and total_active_count >= MIN_FORECAST_BOOKINGS:
        y = np.array([pt["unitDaysDemand"] for pt in history_points], dtype=float)
        x = np.arange(len(y), dtype=float)
        slope, intercept = np.polyfit(x, y, 1)
        fitted = slope * x + intercept
        residuals = y - fitted
        std_err = float(np.std(residuals, ddof=1)) if len(y) > 2 else 0.0
        moving_avg = float(np.mean(y[-min(3, len(y)):]))

        last_week_start = date.fromisoformat(history_points[-1]["periodStart"])
        for step in range(1, 5):
            idx = len(y) - 1 + step
            trend_pred = max(0.0, float(slope * idx + intercept))
            blended_pred = max(0.0, 0.5 * trend_pred + 0.5 * moving_avg)
            forecast_points.append({
                "periodStart": (last_week_start + timedelta(weeks=step)).isoformat(),
                "projectedUnitDays": round(blended_pred, 1),
                "lowerBoundUnitDays": round(max(0.0, blended_pred - std_err), 1),
                "upperBoundUnitDays": round(blended_pred + std_err, 1),
            })
        forecast = {
            "status": "AVAILABLE",
            "forecastAvailable": True,
            "modelName": "NumPy Linear Trend + 3-Week Moving Average Ensemble",
            "observedWeeks": distinct_weeks,
            "observedBookings": total_active_count,
            "weeklyTrendSlopeUnitDays": round(float(slope), 2),
            "message": f"Forecast computed from {distinct_weeks} weekly buckets ({total_active_count} active/completed bookings).",
            "history": history_points,
            "projections": forecast_points,
        }
    else:
        forecast = {
            "status": "INSUFFICIENT_DATA",
            "forecastAvailable": False,
            "modelName": "NumPy Linear Trend + 3-Week Moving Average Ensemble",
            "observedWeeks": distinct_weeks,
            "observedBookings": total_active_count,
            "weeklyTrendSlopeUnitDays": None,
            "message": (
                f"Insufficient historical booking periods for demand forecasting "
                f"({distinct_weeks}/{MIN_FORECAST_WEEKS} distinct weeks, {total_active_count}/{MIN_FORECAST_BOOKINGS} bookings). "
                "Displaying observed booking metrics only."
            ),
            "history": history_points,
            "projections": [],
        }

    return {
        "generatedDate": generated_date.isoformat(),
        "summary": summary,
        "categoryDemand": category_rows,
        "equipmentPerformance": equip_rows,
        "forecast": forecast,
    }


def render_csv(report: Dict[str, Any]) -> str:
    buf = io.StringIO()
    writer = csv.writer(buf, lineterminator="\n")
    s = report["summary"]
    writer.writerow(["Section", "Metric / Name", "Bookings", "Unit-Days", "Utilization %", "Est. Revenue (INR)", "Maint. Cost (INR)", "Waitlist", "Notes"])
    writer.writerow([
        "SUMMARY", "Fleet KPI Overview", s["totalBookings"], s["totalUnitDaysRented"],
        s["fleetUtilizationPct"] if s["fleetUtilizationPct"] is not None else "N/A",
        s["estimatedRentalRevenueInr"], s["maintenanceExpenditureInr"], s["activeWaitlistCount"],
        sanitize_csv_cell(s["revenueAccountingDisclaimer"])
    ])
    for cat in report["categoryDemand"]:
        writer.writerow([
            "CATEGORY", sanitize_csv_cell(cat["categoryName"]), cat["bookingsCount"], cat["unitDaysRented"],
            cat["utilizationPct"] if cat["utilizationPct"] is not None else "N/A",
            cat["estimatedRevenueInr"], "", "", ""
        ])
    for eq in report["equipmentPerformance"]:
        writer.writerow([
            "EQUIPMENT", sanitize_csv_cell(eq["equipmentName"]), eq["bookingsCount"], eq["unitDaysRented"],
            eq["utilizationPct"] if eq["utilizationPct"] is not None else "N/A",
            eq["estimatedRevenueInr"], eq["maintenanceCostInr"], eq["waitlistCount"],
            sanitize_csv_cell(eq["categoryName"])
        ])
    fc = report["forecast"]
    writer.writerow(["FORECAST", fc["status"], fc["observedBookings"], "", "", "", "", "", sanitize_csv_cell(fc["message"])])
    for proj in fc["projections"]:
        writer.writerow([
            "FORECAST_WEEK", proj["periodStart"], "", proj["projectedUnitDays"], "", "", "", "",
            f"Range {proj['lowerBoundUnitDays']}..{proj['upperBoundUnitDays']} unit-days"
        ])
    return buf.getvalue()


def main() -> int:
    parser = argparse.ArgumentParser(description="ProtoPool Pandas/NumPy Owner Analytics Engine")
    parser.add_argument("--input", help="Path to JSON input file (defaults to stdin)")
    parser.add_argument("--format", choices=["json", "csv"], default="json")
    parser.add_argument("--output", help="Optional output file path")
    args = parser.parse_args()

    raw = Path(args.input).read_text(encoding="utf-8") if args.input else sys.stdin.read()
    payload = json.loads(raw)
    report = analyze_payload(payload)
    out_text = render_csv(report) if args.format == "csv" else json.dumps(report, indent=2)

    if args.output:
        Path(args.output).write_text(out_text, encoding="utf-8")
    else:
        sys.stdout.write(out_text)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
