# ProtoPool Intelligent Analytics (Python + Pandas + NumPy — Phase 7)

This directory contains ProtoPool's operational analytics and demand-forecasting pipeline backed by **Python 3.9+**, **Pandas**, and **NumPy**.

## Implemented Modules
- `protopool_analytics.py`: CLI & subprocess JSON-to-JSON/CSV analytics engine invoked by `OwnerAnalyticsService` (or standalone via `python3 analytics/protopool_analytics.py --input export.json --format json`).
- `http_handler.py` & `main.py`: Lightweight Flask HTTP wrapper (`main:app` exposing `GET /health` and `POST /analyze`) used when deployed as Vercel's internal `analytics` Python service.
  - Category demand, booking trends, waitlist pressure, maintenance expenditure, and 30-day inventory utilization (with zero-capacity division guards).
  - Honest financial separation: **Estimated Rental Revenue** (`CONFIRMED` + `ISSUED` + `RETURNED` subtotals) vs **Refundable Deposits Tracked** (`CONFIRMED` + `ISSUED`), without claiming live payment settlement.
  - **Verified Student Rental Savings**: computed strictly over bookings carrying an explicit DB `reference_purchase_price_inr` in `equipment_coa_specs`.
  - **4-Week Demand Forecast**: NumPy Linear Trend (`np.polyfit`) + 3-Week Moving Average Ensemble with residual band; automatically emits `status = "INSUFFICIENT_DATA"` when fewer than 4 distinct weeks or 3 active bookings exist.
- `test_analytics.py`: `unittest` suite verifying sparse `INSUFFICIENT_DATA` honesty, zero-capacity guards, multi-week forecasting, verified savings, and CSV formula-injection escaping.

## Commands
```bash
/usr/bin/python3 -m unittest discover -s analytics -p "test_*.py" -v
```
