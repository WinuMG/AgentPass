"""Made-up data for the MediBot demo: doctors, patient records, medicine prices, and what the tools create.

Everything lives in memory and is lost on restart. `Store` keeps it behind a lock, so tests can start from a
fresh copy, two tool calls can never book the same slot, and an order can never be paid twice.

Money is in whole Sri Lankan rupees (int). Prices come from this file only: an order's total is computed here,
never taken from the AI.
"""

from __future__ import annotations

import copy
import threading
import uuid
from dataclasses import dataclass, field
from datetime import datetime, timedelta, timezone

# The clinics work in Sri Lanka time; a time without an offset means this.
CLINIC_TIME = timezone(timedelta(hours=5, minutes=30), "Asia/Colombo")

WEEKDAYS = ("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")

DOCTORS: list[dict] = [
    {
        "id": "dr-perera",
        "name": "Dr. Anil Perera",
        "specialty": "cardiology",
        "hospital": "Asiri Central",
        "fee_lkr": 3500,
        "slots": {"monday": ["09:00", "09:30", "10:00"], "wednesday": ["14:00", "14:30"]},
    },
    {
        "id": "dr-fernando",
        "name": "Dr. Nadeesha Fernando",
        "specialty": "pediatrics",
        "hospital": "Lanka Hospitals",
        "fee_lkr": 3000,
        "slots": {"tuesday": ["10:00", "10:30", "11:00"], "thursday": ["16:00"]},
    },
    {
        "id": "dr-silva",
        "name": "Dr. Ruwan Silva",
        "specialty": "dermatology",
        "hospital": "Nawaloka",
        "fee_lkr": 2800,
        "slots": {"friday": ["09:00", "09:30"], "saturday": ["08:30", "09:00"]},
    },
    {
        "id": "dr-jayasinghe",
        "name": "Dr. Kumari Jayasinghe",
        "specialty": "general practice",
        "hospital": "Durdans",
        "fee_lkr": 2000,
        "slots": {day: ["08:00", "12:00", "17:00"] for day in WEEKDAYS[:5]},
    },
]

# Keyed by a short name. Which AgentPass account (the token's "sub") owns which record is set with
# PATIENT_LINKS (settings.py), because account ids differ in every database.
PATIENT_RECORDS: dict[str, dict] = {
    "kasun": {
        "name": "Kasun Bandara",
        "blood_group": "O+",
        "allergies": ["penicillin"],
        "conditions": ["mild hypertension"],
        "visits": [{"date": "2026-10-02", "doctor_id": "dr-perera", "note": "Blood pressure check"}],
    },
    "nimal": {
        "name": "Nimal Wijesinghe",
        "blood_group": "A-",
        "allergies": [],
        "conditions": ["asthma"],
        "visits": [{"date": "2026-11-15", "doctor_id": "dr-jayasinghe", "note": "Inhaler renewed"}],
    },
}

MEDICINE_PRICES_LKR: dict[str, int] = {
    "paracetamol 500mg (10)": 120,
    "amlodipine 5mg (30)": 850,
    "salbutamol inhaler": 1450,
    "cetirizine 10mg (10)": 210,
}


# Who every order is paid to.
PAYEE = "medibot-pharmacy"
MAX_ORDER_LINES = 10
MAX_QUANTITY = 10
MAX_UNPAID_ORDERS = 20


class BookingError(ValueError):
    """A booking that cannot be made; the message is safe to show."""


class OrderError(ValueError):
    """An order or payment that cannot be made; the message is safe to show."""


@dataclass
class Store:
    doctors: list[dict] = field(default_factory=lambda: copy.deepcopy(DOCTORS))
    records: dict[str, dict] = field(default_factory=lambda: copy.deepcopy(PATIENT_RECORDS))
    medicine_prices: dict[str, int] = field(default_factory=lambda: dict(MEDICINE_PRICES_LKR))
    appointments: list[dict] = field(default_factory=list)
    orders: list[dict] = field(default_factory=list)
    payments: list[dict] = field(default_factory=list)
    patient_links: dict[str, str] = field(default_factory=dict)
    # (patient, idempotency key) -> the order it placed
    _order_keys: dict[tuple[str, str], str] = field(default_factory=dict, repr=False)
    _lock: threading.Lock = field(default_factory=threading.Lock, repr=False)

    def __post_init__(self) -> None:
        unknown = set(self.patient_links.values()) - set(self.records)
        if unknown:
            raise ValueError(f"PATIENT_LINKS names records that do not exist: {sorted(unknown)}")

    def record_of(self, patient: str) -> dict | None:
        """The record that belongs to this AgentPass account, if one is linked."""
        key = self.patient_links.get(patient)
        return copy.deepcopy(self.records[key]) if key is not None else None

    def doctor(self, doctor_id: str) -> dict | None:
        return next((doctor for doctor in self.doctors if doctor["id"] == doctor_id), None)

    def free_slots(self, doctor: dict, day: datetime) -> list[str]:
        """The doctor's free times on that date, as HH:MM in clinic time."""
        weekday = WEEKDAYS[day.weekday()]
        taken = {
            appointment["starts_at"]
            for appointment in self.appointments
            if appointment["doctor_id"] == doctor["id"]
        }
        free = []
        for slot in doctor["slots"].get(weekday, []):
            hour, minute = (int(part) for part in slot.split(":"))
            starts = day.replace(hour=hour, minute=minute, second=0, microsecond=0, tzinfo=CLINIC_TIME)
            if starts.isoformat() not in taken:
                free.append(slot)
        return free

    def check_booking(self, doctor_id: str, starts_at: datetime, now: datetime) -> tuple[dict, datetime]:
        """The doctor and the slot in clinic time, when it is a free, real slot within the next 90 days;
        BookingError otherwise. Books nothing."""
        doctor = self.doctor(doctor_id)
        if doctor is None:
            raise BookingError(f"No doctor with id {doctor_id!r}")
        if starts_at <= now:
            raise BookingError("That time has already passed")
        if starts_at > now + timedelta(days=90):
            raise BookingError("Appointments can be booked at most 90 days ahead")
        local = starts_at.astimezone(CLINIC_TIME).replace(second=0, microsecond=0)
        slot = local.strftime("%H:%M")
        if local != starts_at or slot not in doctor["slots"].get(WEEKDAYS[local.weekday()], []):
            raise BookingError(f"{doctor['name']} has no slot at {slot} on {WEEKDAYS[local.weekday()]}s")
        if slot not in self.free_slots(doctor, local):
            raise BookingError("That slot is already taken")
        return doctor, local

    def book(
        self, doctor_id: str, starts_at: datetime, patient: str, booked_by: str | None, now: datetime
    ) -> dict:
        """Books one slot. Checked again under the lock, so two calls can never both get it."""
        with self._lock:
            doctor, local = self.check_booking(doctor_id, starts_at, now)
            appointment = {
                "id": "apt-" + uuid.uuid4().hex[:12],
                "doctor_id": doctor_id,
                "doctor": doctor["name"],
                "hospital": doctor["hospital"],
                "starts_at": local.isoformat(),
                "fee_lkr": doctor["fee_lkr"],
                "patient": patient,
                "booked_by": booked_by,
                "booked_at": now.isoformat(),
            }
            self.appointments.append(appointment)
            return dict(appointment)

    def price(self, items: list[tuple[str, int]]) -> list[dict]:
        """The lines of an order with this server's prices; OrderError when it cannot be ordered. Names are
        matched without case; the same medicine twice is one line."""
        if not 1 <= len(items) <= MAX_ORDER_LINES:
            raise OrderError(f"Order between 1 and {MAX_ORDER_LINES} medicines")
        lines: dict[str, int] = {}
        for name, quantity in items:
            key = name.strip().lower()
            if key not in self.medicine_prices:
                raise OrderError(f"Unknown medicine {name!r}; available: {', '.join(self.medicine_prices)}")
            lines[key] = lines.get(key, 0) + quantity
            if quantity < 1 or lines[key] > MAX_QUANTITY:
                raise OrderError(f"Order between 1 and {MAX_QUANTITY} of each medicine")
        return [
            {"name": key, "quantity": quantity, "unit_price_lkr": self.medicine_prices[key]}
            for key, quantity in lines.items()
        ]

    def order(
        self,
        items: list[tuple[str, int]],
        patient: str,
        ordered_by: str | None,
        now: datetime,
        repeat_key: str | None = None,
    ) -> dict:
        """Saves an order awaiting payment. The same `repeat_key` from the same person gives the order it
        placed the first time, never a second one."""
        order_lines = self.price(items)
        with self._lock:
            placed = self._order_keys.get((patient, repeat_key)) if repeat_key is not None else None
            if placed is not None:
                earlier = next(o for o in self.orders if o["id"] == placed)
                if earlier["items"] != order_lines:
                    raise OrderError("This Idempotency-Key was already used for a different order")
                return copy.deepcopy(earlier)
            unpaid = sum(
                1 for o in self.orders if o["patient"] == patient and o["status"] == "awaiting_payment"
            )
            if unpaid >= MAX_UNPAID_ORDERS:
                raise OrderError("Too many unpaid orders: pay one of them first")
            order = {
                "id": "ord-" + uuid.uuid4().hex,
                "patient": patient,
                "ordered_by": ordered_by,
                "items": order_lines,
                "total_lkr": sum(line["quantity"] * line["unit_price_lkr"] for line in order_lines),
                "payee": PAYEE,
                "status": "awaiting_payment",
                "ordered_at": now.isoformat(),
            }
            self.orders.append(order)
            if repeat_key is not None:
                self._order_keys[(patient, repeat_key)] = order["id"]
            return copy.deepcopy(order)

    def find_order(self, order_id: str) -> dict | None:
        """Any order with this id, whoever it belongs to: the caller must check "patient"."""
        with self._lock:
            order = next((o for o in self.orders if o["id"] == order_id), None)
            return copy.deepcopy(order) if order is not None else None

    def mark_paid(
        self,
        order_id: str,
        patient: str,
        amount: int,
        payee: str,
        paid_by: str | None,
        approval: str,
        now: datetime,
    ) -> dict:
        """Pays the order once. Every check is repeated under the lock, so two payments of one order (even
        with two different approvals) can never both succeed."""
        with self._lock:
            order = next((o for o in self.orders if o["id"] == order_id and o["patient"] == patient), None)
            if order is None:
                raise OrderError("No such order")
            if order["status"] != "awaiting_payment":
                raise OrderError("This order is already paid")
            if amount != order["total_lkr"] or payee != order["payee"]:
                raise OrderError("The amount and payee must be the order's")
            payment = {
                "id": "pay-" + uuid.uuid4().hex,
                "order_id": order_id,
                "amount_lkr": amount,
                "payee": payee,
                "patient": patient,
                "paid_by": paid_by,
                "approval": approval,
                "paid_at": now.isoformat(),
            }
            order["status"] = "paid"
            order["payment_id"] = payment["id"]
            self.payments.append(payment)
            return dict(payment)
