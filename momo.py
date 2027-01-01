"""MTN MoMo payments, SANDBOX (test money) only."""
import hmac
import os
import time
import uuid

import httpx
from fastapi import Depends, HTTPException
from pydantic import BaseModel
from sqlalchemy import Column, Integer, String, insert, select, update

from coins import PACKS, WELCOME_COINS

BASE = "https://sandbox.momodeveloper.mtn.com/collection"


class Buy(BaseModel):
    pack: str
    phone: str


def headers(**extra):
    """Gets a short-lived token and builds the headers MTN needs."""
    sub = os.getenv("MOMO_SUBSCRIPTION_KEY")
    user, key = os.getenv("MOMO_API_USER"), os.getenv("MOMO_API_KEY")
    if not (sub and user and key):
        raise HTTPException(503, "MoMo is not set up.")
    r = httpx.post(BASE + "/token/", auth=(user, key),
                   headers={"Ocp-Apim-Subscription-Key": sub}, timeout=30)
    if r.status_code != 200:
        raise HTTPException(502, f"MoMo login failed ({r.status_code}).")
    return {"Authorization": "Bearer " + r.json()["access_token"],
            "Ocp-Apim-Subscription-Key": sub,
            "X-Target-Environment": "sandbox", **extra}


def request_to_pay(reference, amount, phone):
    r = httpx.post(BASE + "/v1_0/requesttopay", timeout=30,
                   headers=headers(**{"X-Reference-Id": reference}),
                   json={"amount": str(amount), "currency": "EUR",  # sandbox uses EUR
                         "externalId": reference,
                         "payer": {"partyIdType": "MSISDN", "partyId": phone},
                         "payerMessage": "Coins", "payeeNote": "Coins"})
    if r.status_code != 202:
        raise HTTPException(502, f"MoMo refused the request ({r.status_code}).")


def payment_status(reference):
    r = httpx.get(f"{BASE}/v1_0/requesttopay/{reference}", headers=headers(), timeout=30)
    if r.status_code != 200:
        raise HTTPException(502, f"Could not check payment ({r.status_code}).")
    return r.json()


def setup_momo(app, Base, engine, SessionLocal, current_customer, is_owner):

    class Order(Base):
        __tablename__ = "momo_orders"
        reference = Column(String(36), primary_key=True)
        uid = Column(String(128), nullable=False)
        coins = Column(Integer, nullable=False)
        status = Column(String(20), nullable=False)

    Base.metadata.create_all(bind=engine, tables=[Order.__table__])

    def owner_only(customer):
        # Test money must never give real users coins
        if not is_owner(customer):
            raise HTTPException(403, "MoMo is still being tested.")

    @app.post("/momo/buy")
    def buy(data: Buy, customer=Depends(current_customer)):
        owner_only(customer)
        pack = PACKS.get(data.pack)
        if not pack or not data.phone.isdigit():
            raise HTTPException(400, "Wrong pack or phone number.")
        reference = str(uuid.uuid4())
        with SessionLocal() as db:
            db.add(Order(reference=reference, uid=customer.uid,
                         coins=pack["coins"], status="pending"))
            db.commit()
        request_to_pay(reference, pack["price"], data.phone)
        return {"reference": reference}

    @app.get("/momo/status/{reference}")
    def status(reference: str, customer=Depends(current_customer)):
        owner_only(customer)
        with SessionLocal() as db:
            order = db.get(Order, reference)
            if not order or order.uid != customer.uid:
                raise HTTPException(404, "Payment not found.")
            if order.status == "pending":
                result = payment_status(reference)["status"]
                if result == "SUCCESSFUL":
                    # Only one request can move pending -> paid, so coins are added once
                    won = db.execute(update(Order).where(
                        Order.reference == reference, Order.status == "pending"
                    ).values(status="paid")).rowcount == 1
                    if won:
                        wallets = Base.metadata.tables["coin_wallets"]
                        history = Base.metadata.tables["coin_history"]
                        if not db.execute(select(wallets).where(wallets.c.uid == order.uid)).first():
                            db.execute(insert(wallets).values(uid=order.uid, balance=WELCOME_COINS))
                        db.execute(update(wallets).where(wallets.c.uid == order.uid)
                                   .values(balance=wallets.c.balance + order.coins))
                        db.execute(insert(history).values(
                            uid=order.uid, change=order.coins, reason="momo test"))
                    db.commit()
                elif result == "FAILED":
                    order.status = "failed"
                    db.commit()
                db.refresh(order)
            return {"status": order.status}

    @app.get("/momo/test")
    def test(code: str = ""):
        """Open in a browser to check the keys. Gives no coins."""
        secret = os.getenv("MOMO_TEST_CODE", "")
        if not secret or not hmac.compare_digest(code.encode(), secret.encode()):
            raise HTTPException(404, "Not found.")
        reference = str(uuid.uuid4())
        request_to_pay(reference, 500, "256770000000")
        time.sleep(3)
        return {"status": payment_status(reference).get("status")}
