#!/usr/bin/env python3
"""Generate synthetic billing reconciliation CSV files."""

from __future__ import annotations

import argparse
import csv
import json
import random
from dataclasses import dataclass
from datetime import date, datetime, timedelta, timezone
from decimal import Decimal, ROUND_HALF_UP
from pathlib import Path


CURRENCIES = ["USD", "EUR", "GBP", "SGD"]
PROVIDERS = ["NorthStarPay", "BlueRiverAcquirer", "AtlasWallet"]
CENT = Decimal("0.01")


@dataclass(frozen=True)
class OrderRow:
    order_id: str
    customer_id: str
    created_at: datetime
    amount: Decimal
    currency: str
    expected_settlement_date: date


@dataclass(frozen=True)
class PaymentRow:
    payment_id: str
    order_id: str
    provider: str
    paid_at: datetime
    amount: Decimal
    currency: str
    settlement_id: str


def money(value: Decimal | int | str) -> Decimal:
    return Decimal(value).quantize(CENT, rounding=ROUND_HALF_UP)


def iso(dt: datetime) -> str:
    return dt.isoformat()


def different_currency(currency: str) -> str:
    return next(item for item in CURRENCIES if item != currency)


def pick_cases(order_ids: list[str], count: int, rng: random.Random) -> set[str]:
    count = max(0, min(count, len(order_ids)))
    chosen = set(rng.sample(order_ids, count))
    order_ids[:] = [order_id for order_id in order_ids if order_id not in chosen]
    return chosen


def generate(args: argparse.Namespace) -> None:
    rng = random.Random(args.seed)
    output = Path(args.output)
    output.mkdir(parents=True, exist_ok=True)

    duplicate_count = max(20, int(args.orders * 0.012))
    orphan_count = max(100, int(args.orders * 0.01))
    missing_count = max(0, args.orders + duplicate_count + orphan_count - args.payments)
    amount_mismatch_count = max(50, int(args.orders * 0.014))
    currency_mismatch_count = max(25, int(args.orders * 0.006))
    settlement_delay_count = max(75, int(args.orders * 0.018))
    refund_mismatch_count = max(25, int(args.orders * 0.005))
    timezone_cutoff_count = max(50, int(args.orders * 0.01))
    normal_refund_count = max(200, int(args.orders * 0.018))

    base = datetime(2026, 1, 1, 0, 0, tzinfo=timezone.utc)
    orders: list[OrderRow] = []
    for index in range(1, args.orders + 1):
        created_at = base + timedelta(minutes=rng.randint(0, 90 * 24 * 60))
        amount = money(Decimal(rng.randint(900, 45000)) / Decimal("100"))
        order = OrderRow(
            order_id=f"ORD-{index:08d}",
            customer_id=f"CUS-{rng.randint(1, args.orders // 3 + 1):07d}",
            created_at=created_at,
            amount=amount,
            currency=rng.choice(CURRENCIES),
            expected_settlement_date=(created_at + timedelta(days=2)).date(),
        )
        orders.append(order)

    available = [order.order_id for order in orders]
    missing = pick_cases(available, missing_count, rng)
    duplicates = pick_cases(available, duplicate_count, rng)
    amount_mismatches = pick_cases(available, amount_mismatch_count, rng)
    currency_mismatches = pick_cases(available, currency_mismatch_count, rng)
    refund_mismatches = pick_cases(available, refund_mismatch_count, rng)
    settlement_delays = pick_cases(available, settlement_delay_count, rng)
    timezone_cutoffs = pick_cases(available, timezone_cutoff_count, rng)
    normal_refunds = pick_cases(available, normal_refund_count, rng)

    order_by_id = {order.order_id: order for order in orders}
    adjusted_orders: list[OrderRow] = []
    eastern_cutoff = timezone(timedelta(hours=-5))
    for order in orders:
        if order.order_id not in timezone_cutoffs:
            adjusted_orders.append(order)
            continue
        local_time = datetime(2026, 2, rng.randint(1, 20), 23, rng.randint(45, 59), tzinfo=eastern_cutoff)
        adjusted_orders.append(
            OrderRow(
                order_id=order.order_id,
                customer_id=order.customer_id,
                created_at=local_time,
                amount=order.amount,
                currency=order.currency,
                expected_settlement_date=(local_time.astimezone(timezone.utc) + timedelta(days=2)).date(),
            )
        )
    orders = adjusted_orders
    order_by_id = {order.order_id: order for order in orders}

    payments: list[PaymentRow] = []
    settlements: list[dict[str, str]] = []
    payment_by_order: dict[str, PaymentRow] = {}

    def add_payment(order: OrderRow, duplicate_suffix: str = "") -> PaymentRow:
        sequence = len(payments) + 1
        payment_id = f"PAY-{sequence:09d}{duplicate_suffix}"
        settlement_id = f"SET-{sequence:09d}{duplicate_suffix}"
        paid_at = order.created_at + timedelta(minutes=rng.randint(1, 180))
        amount = order.amount
        currency = order.currency
        if order.order_id in amount_mismatches and not duplicate_suffix:
            amount = money(order.amount + Decimal(rng.choice(["-7.25", "4.40", "13.10"])))
        if order.order_id in currency_mismatches and not duplicate_suffix:
            currency = different_currency(order.currency)
        payment = PaymentRow(
            payment_id=payment_id,
            order_id=order.order_id,
            provider=rng.choice(PROVIDERS),
            paid_at=paid_at,
            amount=amount,
            currency=currency,
            settlement_id=settlement_id,
        )
        payments.append(payment)
        if not duplicate_suffix:
            payment_by_order[order.order_id] = payment

        settlement_date = order.expected_settlement_date
        if order.order_id in settlement_delays and not duplicate_suffix:
            settled_at = datetime.combine(settlement_date + timedelta(days=rng.randint(1, 4)), datetime.min.time(), tzinfo=timezone.utc)
            settled_at += timedelta(hours=rng.randint(8, 18))
        else:
            settled_at = datetime.combine(settlement_date, datetime.min.time(), tzinfo=timezone.utc) + timedelta(hours=rng.randint(1, 16))

        settlements.append(
            {
                "settlement_id": settlement_id,
                "payment_id": payment_id,
                "provider": payment.provider,
                "settled_at": iso(settled_at),
                "amount": f"{payment.amount:.2f}",
                "currency": payment.currency,
                "expected_settlement_date": settlement_date.isoformat(),
            }
        )
        return payment

    for order in orders:
        if order.order_id in missing:
            continue
        add_payment(order)
        if order.order_id in duplicates:
            add_payment(order, "-DUP")

    for index in range(1, orphan_count + 1):
        amount = money(Decimal(rng.randint(500, 20000)) / Decimal("100"))
        payment_id = f"PAY-ORPHAN-{index:07d}"
        payments.append(
            PaymentRow(
                payment_id=payment_id,
                order_id=f"ORD-UNKNOWN-{index:07d}",
                provider=rng.choice(PROVIDERS),
                paid_at=base + timedelta(minutes=rng.randint(0, 90 * 24 * 60)),
                amount=amount,
                currency=rng.choice(CURRENCIES),
                settlement_id=f"SET-ORPHAN-{index:07d}",
            )
        )

    orphan_sequence = orphan_count + 1
    while len(payments) < args.payments:
        amount = money(Decimal(rng.randint(500, 20000)) / Decimal("100"))
        payment_id = f"PAY-ORPHAN-{orphan_sequence:07d}"
        payments.append(
            PaymentRow(
                payment_id=payment_id,
                order_id=f"ORD-UNKNOWN-{orphan_sequence:07d}",
                provider=rng.choice(PROVIDERS),
                paid_at=base + timedelta(minutes=rng.randint(0, 90 * 24 * 60)),
                amount=amount,
                currency=rng.choice(CURRENCIES),
                settlement_id=f"SET-ORPHAN-{orphan_sequence:07d}",
            )
        )
        orphan_sequence += 1

    refunds: list[dict[str, str]] = []
    refund_index = 1
    for order_id in sorted(normal_refunds):
        payment = payment_by_order.get(order_id)
        if payment is None:
            continue
        refund_amount = money(max(Decimal("1.00"), payment.amount * Decimal(rng.choice(["0.10", "0.20", "0.35"]))))
        refunds.append(
            {
                "refund_id": f"REF-{refund_index:08d}",
                "order_id": order_id,
                "payment_id": payment.payment_id,
                "refunded_at": iso(payment.paid_at + timedelta(days=rng.randint(1, 14))),
                "amount": f"{refund_amount:.2f}",
                "currency": payment.currency,
            }
        )
        refund_index += 1

    for order_id in sorted(refund_mismatches):
        payment = payment_by_order.get(order_id)
        order = order_by_id[order_id]
        if payment is None:
            continue
        refunds.append(
            {
                "refund_id": f"REF-{refund_index:08d}",
                "order_id": order_id,
                "payment_id": payment.payment_id,
                "refunded_at": iso(payment.paid_at + timedelta(days=rng.randint(1, 8))),
                "amount": f"{money(order.amount + Decimal('11.00')):.2f}",
                "currency": order.currency,
            }
        )
        refund_index += 1

    write_orders(output / "orders.csv", orders)
    write_payments(output / "payments.csv", payments)
    write_dicts(
        output / "refunds.csv",
        ["refund_id", "order_id", "payment_id", "refunded_at", "amount", "currency"],
        refunds,
    )
    write_dicts(
        output / "provider_settlements.csv",
        ["settlement_id", "payment_id", "provider", "settled_at", "amount", "currency", "expected_settlement_date"],
        settlements,
    )

    if args.expected_breakdown:
        # These are the fixture assignments under an unscoped run with zero
        # settlement grace and refund tolerance, independent of the engine.
        expected = {
            "UNMATCHED_ORDER": len(missing),
            "DUPLICATE_PAYMENT": len(duplicates),
            "AMOUNT_MISMATCH": len(amount_mismatches) + len(currency_mismatches),
            "REFUND_MISMATCH": len(refund_mismatches),
            "SETTLEMENT_DELAYED": len(settlement_delays),
        }
        expected["MATCHED"] = len(orders) - sum(expected.values())
        expected["ORPHAN_PAYMENT"] = sum(row.order_id not in order_by_id for row in payments)
        (output / "expected-breakdown.json").write_text(json.dumps(expected, indent=2) + "\n", encoding="utf-8")

    print(f"Wrote {len(orders):,} orders")
    print(f"Wrote {len(payments):,} payments")
    print(f"Wrote {len(refunds):,} refunds")
    print(f"Wrote {len(settlements):,} provider settlements")


def write_orders(path: Path, rows: list[OrderRow]) -> None:
    with path.open("w", newline="", encoding="utf-8") as handle:
        writer = csv.writer(handle)
        writer.writerow(["order_id", "customer_id", "order_created_at", "amount", "currency", "expected_settlement_date"])
        for row in rows:
            writer.writerow(
                [
                    row.order_id,
                    row.customer_id,
                    iso(row.created_at),
                    f"{row.amount:.2f}",
                    row.currency,
                    row.expected_settlement_date.isoformat(),
                ]
            )


def write_payments(path: Path, rows: list[PaymentRow]) -> None:
    with path.open("w", newline="", encoding="utf-8") as handle:
        writer = csv.writer(handle)
        writer.writerow(["payment_id", "order_id", "provider", "paid_at", "amount", "currency", "settlement_id"])
        for row in rows:
            writer.writerow(
                [
                    row.payment_id,
                    row.order_id,
                    row.provider,
                    iso(row.paid_at),
                    f"{row.amount:.2f}",
                    row.currency,
                    row.settlement_id,
                ]
            )


def write_dicts(path: Path, headers: list[str], rows: list[dict[str, str]]) -> None:
    with path.open("w", newline="", encoding="utf-8") as handle:
        writer = csv.DictWriter(handle, fieldnames=headers)
        writer.writeheader()
        writer.writerows(rows)


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Generate synthetic billing reconciliation CSV data.")
    parser.add_argument("--output", default="sample-data", help="Output directory for CSV files.")
    parser.add_argument("--orders", type=int, default=50_000, help="Number of order rows to generate.")
    parser.add_argument("--payments", type=int, default=48_000, help="Minimum number of payment rows to generate.")
    parser.add_argument("--seed", type=int, default=20260607, help="Deterministic random seed.")
    parser.add_argument("--expected-breakdown", action="store_true", help="Write the expected counts for the default run rules.")
    return parser.parse_args()


if __name__ == "__main__":
    generate(parse_args())
