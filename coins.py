"""In-app coins. Switched on only when COINS_ENABLED=true."""
import os
from datetime import datetime, timedelta, timezone

from fastapi import Depends, HTTPException
from pydantic import BaseModel, Field
from sqlalchemy import Column, DateTime, Integer, String, update
from sqlalchemy.exc import IntegrityError

COSTS = {"chat": 2, "attachment": 5, "speech": 2, "image": 20, "music_video": 10, "ai_video": 180}
PACKS = {
    "small": {"price": 2000, "coins": 200},
    "medium": {"price": 5000, "coins": 550},
    "large": {"price": 10000, "coins": 1150},
}
WELCOME_COINS = 20
FREE_CHATS_PER_DAY = 30
UGANDA = timezone(timedelta(hours=3))


def enabled():
    return os.getenv("COINS_ENABLED", "false").lower() == "true"


class Gift(BaseModel):
    email: str
    coins: int = Field(gt=0, le=100000)


def setup_coins(app, Base, engine, SessionLocal, Customer, current_customer, is_owner):

    class Wallet(Base):
        __tablename__ = "coin_wallets"
        uid = Column(String(128), primary_key=True)
        balance = Column(Integer, nullable=False)

    class Entry(Base):
        __tablename__ = "coin_history"
        id = Column(Integer, primary_key=True, autoincrement=True)
        uid = Column(String(128), index=True, nullable=False)
        change = Column(Integer, nullable=False)
        reason = Column(String(50), nullable=False)
        created_at = Column(DateTime(timezone=True), nullable=False,
                            default=lambda: datetime.now(timezone.utc))

    Base.metadata.create_all(bind=engine, tables=[Wallet.__table__, Entry.__table__])

    def ensure_wallet(uid):
        with SessionLocal() as db:
            if db.get(Wallet, uid):
                return
            db.add(Wallet(uid=uid, balance=WELCOME_COINS))
            db.add(Entry(uid=uid, change=WELCOME_COINS, reason="welcome"))
            try:
                db.commit()
            except IntegrityError:
                db.rollback()

    def change(uid, amount, reason):
        """Adds or takes coins in one step. False if there are not enough."""
        ensure_wallet(uid)
        with SessionLocal() as db:
            query = update(Wallet).where(Wallet.uid == uid)
            if amount < 0:
                query = query.where(Wallet.balance >= -amount)
            done = db.execute(query.values(balance=Wallet.balance + amount)).rowcount == 1
            if done:
                db.add(Entry(uid=uid, change=amount, reason=reason))
            db.commit()
            return done

    def midnight():
        start = datetime.now(UGANDA).replace(hour=0, minute=0, second=0, microsecond=0)
        return start.astimezone(timezone.utc)

    def free_chats_used(db, uid):
        return (db.query(Entry).filter(Entry.uid == uid, Entry.reason == "free chat",
                                       Entry.created_at >= midnight()).count())

    def take_free_chat(uid):
        """Uses one of today's free chats. Returns its id, or None if none are left."""
        with SessionLocal() as db:
            if free_chats_used(db, uid) >= FREE_CHATS_PER_DAY:
                return None
            entry = Entry(uid=uid, change=0, reason="free chat")
            db.add(entry)
            db.commit()
            return entry.id

    def charge(feature):
        def take(customer=Depends(current_customer)):
            if not enabled() or is_owner(customer):
                yield
                return
            uid, cost = customer.uid, COSTS[feature]
            free = take_free_chat(uid) if feature == "chat" else None
            if free:
                try:
                    yield
                except Exception:
                    with SessionLocal() as db:
                        db.query(Entry).filter(Entry.id == free).delete()
                        db.commit()
                    raise
                return
            if not change(uid, -cost, feature):
                raise HTTPException(402, f"Not enough coins. This needs {cost} coins.")
            try:
                yield
            except Exception:
                change(uid, cost, "refund " + feature)
                raise
        return Depends(take)

    @app.get("/coins")
    def my_coins(customer=Depends(current_customer)):
        ensure_wallet(customer.uid)
        with SessionLocal() as db:
            history = (db.query(Entry).filter(Entry.uid == customer.uid, Entry.reason != "free chat")
                       .order_by(Entry.id.desc()).limit(50).all())
            return {
                "enabled": enabled(),
                "balance": db.get(Wallet, customer.uid).balance,
                "costs": COSTS,
                "free_chats_left": max(0, FREE_CHATS_PER_DAY - free_chats_used(db, customer.uid)),
                "packs": PACKS,
                "history": [{"change": e.change, "reason": e.reason,
                             "at": e.created_at.isoformat()} for e in history],
            }

    @app.post("/coins/give")
    def give_coins(gift: Gift, customer=Depends(current_customer)):
        """Owner only: add coins to a user, for testing."""
        if not is_owner(customer):
            raise HTTPException(403, "Only the owner can give coins.")
        with SessionLocal() as db:
            target = db.query(Customer).filter(Customer.email == gift.email).first()
        if not target:
            raise HTTPException(404, "No user with that email.")
        change(target.uid, gift.coins, "gift")
        return {"given": gift.coins}

    return charge
