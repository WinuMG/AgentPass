"""Made-up data for the MediBot demo: doctors, patient records, medicine prices, and what the tools create.

Everything lives in memory and is lost on restart. `Store` keeps it behind a lock, so tests can start from a
fresh copy and two tool calls can never book the same slot.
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

# Keyed by patient name for now; linking a record to an AgentPass account (the token's "sub") comes with
# get_patient_record.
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


class BookingError(ValueError):
    """A booking that cannot be made; the message is safe to show."""


@dataclass
class Store:
    doctors: list[dict] = field(default_factory=lambda: copy.deepcopy(DOCTORS))
    records: dict[str, dict] = field(default_factory=lambda: copy.deepcopy(PATIENT_RECORDS))
    medicine_prices: dict[str, int] = field(default_factory=lambda: dict(MEDICINE_PRICES_LKR))
    appointments: list[dict] = field(default_factory=list)
    orders: list[dict] = field(default_factory=list)
    payments: list[dict] = field(default_factory=list)
    _lock: threading.Lock = field(default_factory=threading.Lock, repr=False)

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

    def book(
        self, doctor_id: str, starts_at: datetime, patient: str, booked_by: str | None, now: datetime
    ) -> dict:
        """Books one slot; refuses anything that is not a free, real slot within the next 90 days."""
        doctor = self.doctor(doctor_id)
        if doctor is None:
            raise BookingError(f"No doctor with id {doctor_id!r}")
        if starts_at <= now:
            raise BookingError("That time has already passed")
        if starts_at > now + timedelta(days=90):
            raise BookingError("Appointments can be booked at most 90 days ahead")
        local = starts_at.astimezone(CLINIC_TIME)
        slot = local.strftime("%H:%M")
        if slot not in doctor["slots"].get(WEEKDAYS[local.weekday()], []):
            raise BookingError(f"{doctor['name']} has no slot at {slot} on {WEEKDAYS[local.weekday()]}s")
        with self._lock:
            if slot not in self.free_slots(doctor, local):
                raise BookingError("That slot is already taken")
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
