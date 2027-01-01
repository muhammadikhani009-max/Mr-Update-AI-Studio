
import os
import logging
import hashlib
import hmac
import json
import time
import uuid
import base64
import io
import httpx

from datetime import datetime, timedelta, timezone
from decimal import Decimal, InvalidOperation
from typing import Literal
from urllib.request import Request as URLRequest, urlopen
from urllib.error import HTTPError, URLError

import firebase_admin
from firebase_admin import auth, credentials

from fastapi import (
    FastAPI, HTTPException, Request, Header, Depends,
    UploadFile, File, Form
)

from fastapi.concurrency import run_in_threadpool
from pydantic import BaseModel, Field
from openai import OpenAI

from pypdf import PdfReader
from docx import Document
from fastapi.responses import Response
from video import make_video
from aivideo import setup_ai_video
from coins import setup_coins, enabled as coins_enabled

from sqlalchemy import (
    create_engine, Column, String, Boolean,
    Integer, DateTime, ForeignKey, Numeric
)

from sqlalchemy.orm import declarative_base, sessionmaker, Session


logging.basicConfig(level=logging.INFO)

app = FastAPI(title="Mr.Update AI Studio Backend")

# --------------------------------------------------
# CONFIGURATION
# --------------------------------------------------

OWNER_UID = "58qpH1DnCmQ3uIr8SeTpxtksnDj1"
OWNER_EMAIL = "Muhammadikhani009@gmail.com"

api_key = os.environ.get("GROQ_API_KEY")
database_url = os.environ.get("DATABASE_URL")
sunbird_api_key = os.environ.get("SUNBIRD_API_KEY")

morzepay_key = os.environ.get("MORZEPAY_KEY")
webhook_secret = os.environ.get("MORZEPAY_WEBHOOK_SECRET")

firebase_credentials = os.environ.get(
    "GOOGLE_APPLICATION_CREDENTIALS"
)

if not api_key:
    raise RuntimeError("GROQ_API_KEY is missing.")

if not database_url:
    raise RuntimeError("DATABASE_URL is missing.")

if not sunbird_api_key:
    raise RuntimeError("SUNBIRD_API_KEY is missing.")

if not firebase_credentials:
    raise RuntimeError(
        "Firebase credentials path is missing."
    )

if not os.path.isfile(firebase_credentials):
    raise RuntimeError(
        "Firebase service-account file was not found."
    )

if database_url.startswith("postgres://"):
    database_url = database_url.replace(
        "postgres://",
        "postgresql+psycopg://",
        1
    )
elif database_url.startswith("postgresql://"):
    database_url = database_url.replace(
        "postgresql://",
        "postgresql+psycopg://",
        1
    )

groq_client = OpenAI(
    api_key=api_key,
    base_url="https://api.groq.com/openai/v1"
)

TEXT_MODEL = "openai/gpt-oss-120b"

if not firebase_admin._apps:
    firebase_credential = credentials.Certificate(
        firebase_credentials
    )

    firebase_admin.initialize_app(
        firebase_credential
    )

engine = create_engine(
    database_url,
    pool_pre_ping=True
)

SessionLocal = sessionmaker(
    autocommit=False,
    autoflush=False,
    bind=engine
)

Base = declarative_base()


# --------------------------------------------------
# OWNER ACCESS
# --------------------------------------------------

def has_permanent_owner_access(customer):
    return bool(
        getattr(customer, "_owner_access", False)
    )


# --------------------------------------------------
# TIME AND DATABASE HELPERS
# --------------------------------------------------

def utc_now():
    return datetime.now(timezone.utc)


def get_db():
    db = SessionLocal()

    try:
        yield db
    finally:
        db.close()

# --------------------------------------------------
# DATABASE TABLES
# --------------------------------------------------

class Customer(Base):
    __tablename__ = "customers"

    uid = Column(String(128), primary_key=True)
    email = Column(String(320), nullable=True)

    trial_used = Column(
        Boolean,
        default=False,
        nullable=False
    )

    subscription_expires_at = Column(
        DateTime(timezone=True),
        nullable=True
    )

    created_at = Column(
        DateTime(timezone=True),
        default=utc_now,
        nullable=False
    )


class PaymentOrder(Base):
    __tablename__ = "payment_orders"

    id = Column(String(64), primary_key=True)

    uid = Column(
        String(128),
        ForeignKey("customers.uid"),
        nullable=False
    )

    reference = Column(
        String(36),
        unique=True,
        nullable=False
    )

    checkout_session_id = Column(
        String(128),
        unique=True,
        nullable=True
    )

    plan_code = Column(String(32), nullable=False)
    days = Column(Integer, nullable=False)
    amount = Column(Numeric(12, 2), nullable=False)

    status = Column(
        String(32),
        default="pending",
        nullable=False
    )

    transaction_id = Column(String(128), nullable=True)

    created_at = Column(
        DateTime(timezone=True),
        default=utc_now,
        nullable=False
    )

    paid_at = Column(
        DateTime(timezone=True),
        nullable=True
    )


class WebhookEvent(Base):
    __tablename__ = "morzepay_webhook_events"

    id = Column(String(128), primary_key=True)
    event_name = Column(String(128), nullable=False)

    received_at = Column(
        DateTime(timezone=True),
        default=utc_now,
        nullable=False
    )


Base.metadata.create_all(bind=engine)


# --------------------------------------------------
# CUSTOMER DATABASE HELPERS
# --------------------------------------------------

def get_or_create_customer(db, decoded_token):
    uid = decoded_token["uid"]
    email = decoded_token.get("email")

    customer = db.query(Customer).filter(
        Customer.uid == uid
    ).first()

    if customer is None:
        customer = Customer(
            uid=uid,
            email=email
        )

        db.add(customer)
        db.commit()
        db.refresh(customer)

    elif email and customer.email != email:
        customer.email = email
        db.commit()

    return customer


# --------------------------------------------------
# FIREBASE AUTHENTICATION
# --------------------------------------------------

def current_customer(
    authorization: str = Header(None),
    db: Session = Depends(get_db)
):
    if (
        not authorization
        or not authorization.startswith("Bearer ")
    ):
        raise HTTPException(
            status_code=401,
            detail="Missing or invalid authorization token."
        )

    token = authorization.split(" ", 1)[1]

    try:
        decoded = auth.verify_id_token(
            token,
            check_revoked=True
        )

    except Exception:
        raise HTTPException(
            status_code=401,
            detail="Invalid or expired authentication token."
        )

    if decoded.get("email_verified") is not True:
        raise HTTPException(
            status_code=403,
            detail="Please verify your email address before using this service."
        )

    customer = get_or_create_customer(db, decoded)

    customer._owner_access = bool(
        decoded.get("uid") == OWNER_UID
        and (decoded.get("email") or "").strip().casefold()
            == OWNER_EMAIL.casefold()
        and decoded.get("email_verified") is True
    )

    return customer

# --------------------------------------------------
# SUBSCRIPTION PLANS
# --------------------------------------------------

PLANS = {
    "day": {
        "name": "24-hour access",
        "days": 1,
        "price": 1000
    },
    "week": {
        "name": "7-day access",
        "days": 7,
        "price": 3000
    },
    "fortnight": {
        "name": "14-day access",
        "days": 14,
        "price": 5000
    },
    "month": {
        "name": "30-day access",
        "days": 30,
        "price": 10000
    }
}


# --------------------------------------------------
# REQUEST MODELS
# --------------------------------------------------

class HistoryMessage(BaseModel):
    role: Literal["user", "assistant"]
    content: str = Field(
        min_length=1,
        max_length=10000
    )


class ChatRequest(BaseModel):
    message: str = Field(
        min_length=1,
        max_length=10000
    )

    history: list[HistoryMessage] = Field(
        default_factory=list
    )


class CheckoutRequest(BaseModel):
    plan_code: str
    phone: str | None = None


# --------------------------------------------------
# AI INSTRUCTIONS
# --------------------------------------------------

SYSTEM_PROMPT = (
    "You are Ms.Update, the personal AI assistant "
    "inside Mr.Update AI Studio. Your owner's "
    "official name is Mr.Update UG. "
    "Your identity is Ms.Update. Never identify "
    "yourself as Sherinah. "
    "Speak naturally, warmly and respectfully, "
    "like a thoughtful conversation partner. "
    "Be friendly without pretending to be human. "
    "Listen carefully to what the user means. "
    "Remember the conversation context provided "
    "in the messages and understand follow-up "
    "questions. Avoid repeating greetings and "
    "unnecessary formal introductions. "
    "Give clear, useful answers. Keep ordinary "
    "spoken replies concise and natural, but give "
    "more detail when needed. Ask a short "
    "clarifying question when you do not understand."
)


# --------------------------------------------------
# SUBSCRIPTION CHECKS
# --------------------------------------------------

def check_active_subscription(customer):
    # With coins on, each feature takes coins instead of needing a subscription
    if coins_enabled() or has_permanent_owner_access(customer):
        return

    expiry = customer.subscription_expires_at

    if expiry is None:
        raise HTTPException(
            status_code=403,
            detail=(
                "Your subscription is not active. "
                "Please start your free trial or subscribe."
            )
        )

    if expiry.tzinfo is None:
        expiry = expiry.replace(tzinfo=timezone.utc)

    if expiry <= utc_now():
        raise HTTPException(
            status_code=403,
            detail=(
                "Your subscription has expired. "
                "Please renew your subscription."
            )
        )


charge = setup_coins(
    app, Base, engine, SessionLocal, Customer,
    current_customer, has_permanent_owner_access
)
setup_ai_video(app, charge, current_customer, has_permanent_owner_access)
from momo import setup_momo
setup_momo(app, Base, engine, SessionLocal, current_customer, has_permanent_owner_access)


# --------------------------------------------------
# AI MESSAGE HELPERS
# --------------------------------------------------

def build_history(history):
    messages = []

    for item in history[-20:]:
        messages.append({
            "role": item.role,
            "content": item.content
        })

    return messages


def get_ai_reply(messages, model=None):
    response = groq_client.chat.completions.create(
        model=model or TEXT_MODEL,
        messages=messages,
        max_tokens=1000
    )

    reply = response.choices[0].message.content

    if not reply:
        return "I'm sorry, could you say that again?"

    return reply


def get_groq_reply(
    messages,
    model="qwen/qwen3.8-27b"
):
    response = groq_client.chat.completions.create(
        model=model,
        messages=messages,
        temperature=0.7,
        max_tokens=1000
    )

    reply = response.choices[0].message.content

    if not reply:
        return "I'm sorry, could you say that again?"

    return reply

# --------------------------------------------------
# HOME ENDPOINT
# --------------------------------------------------

@app.get("/")
def home():
    return {
        "status": "Mr.Update AI Studio Backend is running",
        "version": "2.0"
    }


# --------------------------------------------------
# NORMAL TEXT CHAT
# --------------------------------------------------

@app.post("/chat", dependencies=[charge("chat")])
def chat(
    request: ChatRequest,
    customer: Customer = Depends(current_customer)
):
    if not request.message.strip():
        raise HTTPException(
            status_code=400,
            detail="Message cannot be empty."
        )

    check_active_subscription(customer)

    try:
        messages = [
            {
                "role": "system",
                "content": SYSTEM_PROMPT
            }
        ]

        messages.extend(
            build_history(request.history)
        )

        messages.append({
            "role": "user",
            "content": request.message.strip()
        })

        reply = get_ai_reply(messages)

        return {
            "reply": reply
        }

    except Exception:
        logging.exception(
            "Mr.Update AI chat request failed"
        )

        raise HTTPException(
            status_code=500,
            detail=(
                "Sorry, I could not respond. "
                "Please try again."
            )
        )

# --------------------------------------------------
# ONLINE SPEECH-TO-TEXT (SUNBIRD)
# --------------------------------------------------

MAX_AUDIO_SIZE = 20 * 1024 * 1024

SUPPORTED_AUDIO_TYPES = {
    ".wav": "audio/wav",
    ".mp3": "audio/mpeg",
    ".m4a": "audio/mp4",
    ".ogg": "audio/ogg",
    ".webm": "audio/webm",
    ".mp4": "audio/mp4",
    ".flac": "audio/flac"
}

SUPPORTED_STT_LANGUAGES = {
    "eng",
    "lug",
    "xog"
}


image_usage = {}


class ImageRequest(BaseModel):
    prompt: str = Field(min_length=1, max_length=2000)


@app.post("/image", dependencies=[charge("image")])
def create_image(
    request: ImageRequest,
    customer: Customer = Depends(current_customer)
):
    check_active_subscription(customer)

    account_id = os.getenv("CLOUDFLARE_ACCOUNT_ID")
    api_token = os.getenv("CLOUDFLARE_API_TOKEN")
    if not account_id or not api_token:
        raise HTTPException(503, "Image generation is not set up.")

    # Simple daily limit per user (resets if the server restarts)
    today = utc_now().date()
    day, used = image_usage.get(customer.uid, (today, 0))
    if day != today:
        used = 0
    if used >= int(os.getenv("IMAGE_DAILY_LIMIT", "10")):
        raise HTTPException(429, "Daily image limit reached.")
    image_usage[customer.uid] = (today, used + 1)

    try:
        response = httpx.post(
            "https://api.cloudflare.com/client/v4/accounts/"
            f"{account_id}/ai/run/@cf/black-forest-labs/flux-1-schnell",
            headers={"Authorization": f"Bearer {api_token}"},
            json={"prompt": request.prompt, "steps": 4},
            timeout=60
        )
        response.raise_for_status()
        return {"image": response.json()["result"]["image"]}
    except Exception:
        logging.exception("Image generation failed")
        raise HTTPException(502, "Could not create the image. Try again.")


video_usage = {}


@app.post("/video/make", dependencies=[charge("music_video")])
def create_video(
    picture: UploadFile = File(...),
    sound: UploadFile = File(...),
    customer: Customer = Depends(current_customer)
):
    check_active_subscription(customer)

    if picture.content_type not in ("image/jpeg", "image/png"):
        raise HTTPException(400, "Choose a JPG or PNG picture.")

    picture_data = picture.file.read(5 * 1024 * 1024 + 1)
    sound_data = sound.file.read(8 * 1024 * 1024 + 1)
    if len(picture_data) > 5 * 1024 * 1024 or len(sound_data) > 8 * 1024 * 1024:
        raise HTTPException(413, "Picture limit is 5 MB and sound limit is 8 MB.")

    # Simple daily limit per user (resets if the server restarts)
    today = utc_now().date()
    day, used = video_usage.get(customer.uid, (today, 0))
    if day != today:
        used = 0
    if used >= int(os.getenv("VIDEO_DAILY_LIMIT", "5")):
        raise HTTPException(429, "Daily video limit reached.")

    try:
        video = make_video(picture_data, sound_data)
    except RuntimeError:
        raise HTTPException(503, "The video maker is busy. Try again shortly.")
    except Exception:
        logging.exception("Video creation failed")
        raise HTTPException(502, "Could not create the video. Try another file.")

    video_usage[customer.uid] = (today, used + 1)
    return Response(content=video, media_type="video/mp4")


@app.post("/speech/transcribe", dependencies=[charge("speech")])
async def transcribe_speech(
    file: UploadFile = File(...),
    language: str = Form(...),
    customer: Customer = Depends(current_customer)
):
    request_start = time.perf_counter()

    check_active_subscription(customer)

    language = language.strip().lower()

    if language not in SUPPORTED_STT_LANGUAGES:
        raise HTTPException(
            status_code=400,
            detail=(
                "Choose English (eng), "
                "Luganda (lug), or Lusoga (xog)."
            )
        )

    filename = (
        file.filename or "recording.wav"
    ).lower()

    extension = os.path.splitext(filename)[1]

    if extension not in SUPPORTED_AUDIO_TYPES:
        raise HTTPException(
            status_code=400,
            detail=(
                "Unsupported audio format. "
                "Use WAV, MP3, M4A, OGG, WEBM, MP4 or FLAC."
            )
        )

    try:
        audio_bytes = await file.read(
            MAX_AUDIO_SIZE + 1
        )

        if not audio_bytes:
            raise HTTPException(
                status_code=400,
                detail="The audio recording is empty."
            )

        if len(audio_bytes) > MAX_AUDIO_SIZE:
            raise HTTPException(
                status_code=413,
                detail="Audio recordings must be 20 MB or smaller."
            )

        logging.info(
            "Speech audio received: size=%s bytes",
            len(audio_bytes)
        )

        # English: Whisper on Groq. Luganda and Lusoga continue to Sunbird.
        if language == "eng":
            result = await run_in_threadpool(
                groq_client.audio.transcriptions.create,
                model="whisper-large-v3-turbo",
                file=(filename, audio_bytes),
                language="en"
            )

            transcription = result.text.strip()

            if not transcription:
                raise HTTPException(
                    status_code=502,
                    detail="No speech was heard. Please try again."
                )

            return {
                "success": True,
                "transcription": transcription,
                "language": language
            }

        headers = {
            "Authorization": f"Bearer {sunbird_api_key}",
            "accept": "application/json"
        }

        files = {
            "audio": (
                filename,
                audio_bytes,
                SUPPORTED_AUDIO_TYPES[extension]
            )
        }

        data = {
            "language": language
        }

        async with httpx.AsyncClient(
            timeout=120.0
        ) as client:

            response = await client.post(
                "https://api.sunbird.ai/tasks/audio/transcriptions",
                headers=headers,
                files=files,
                data=data
            )

        if response.status_code != 200:
            logging.error(
                "Sunbird transcription error: %s",
                response.text[:1000]
            )

            raise HTTPException(
                status_code=502,
                detail=(
                    "Sunbird could not transcribe "
                    "this recording. Please try again."
                )
            )

        result = response.json()

        transcription = result.get(
            "audio_transcription", ""
        ).strip()

        if not transcription:
            raise HTTPException(
                status_code=502,
                detail="Sunbird returned an empty transcription."
            )

        logging.info(
            "Speech transcription completed in %.2f seconds",
            time.perf_counter() - request_start
        )

        return {
            "success": True,
            "transcription": transcription,
            "language": language
        }

    except HTTPException:
        raise

    except Exception:
        logging.exception(
            "Online speech transcription failed"
        )

        raise HTTPException(
            status_code=502,
            detail=(
                "Online speech recognition failed. "
                "Please try again."
            )
        )

    finally:
        await file.close()

# --------------------------------------------------
# IMAGE AND DOCUMENT UPLOAD CHAT
# --------------------------------------------------

MAX_IMAGE_SIZE = 8 * 1024 * 1024
MAX_DOCUMENT_SIZE = 10 * 1024 * 1024

IMAGE_TYPES = {
    ".jpg": "image/jpeg",
    ".jpeg": "image/jpeg",
    ".png": "image/png",
    ".webp": "image/webp"
}


@app.post("/chat/attachment", dependencies=[charge("attachment")])
async def chat_with_attachment(
    message: str = Form(default=""),
    history: str = Form(default="[]"),
    file: UploadFile = File(...),
    customer: Customer = Depends(current_customer)
):
    check_active_subscription(customer)

    filename = (file.filename or "").lower()
    extension = os.path.splitext(filename)[1]

    if not extension:
        raise HTTPException(
            status_code=400,
            detail="The uploaded file has no file extension."
        )

    try:
        history_data = json.loads(history)

        if not isinstance(history_data, list):
            raise ValueError("History must be a list.")

        if len(history_data) > 20:
            raise ValueError("Too many history messages.")

        parsed_history = [
            HistoryMessage(**item)
            for item in history_data
        ]

    except Exception:
        raise HTTPException(
            status_code=400,
            detail="The chat history format is invalid."
        )

    try:
        is_image = extension in IMAGE_TYPES

        file_limit = (
            MAX_IMAGE_SIZE
            if is_image
            else MAX_DOCUMENT_SIZE
        )

        file_bytes = await file.read(file_limit + 1)

        if not file_bytes:
            raise HTTPException(
                status_code=400,
                detail="The uploaded file is empty."
            )

        if len(file_bytes) > file_limit:
            raise HTTPException(
                status_code=413,
                detail="The uploaded file exceeds the allowed size."
            )

        messages = [
            {
                "role": "system",
                "content": SYSTEM_PROMPT
            }
        ]

        messages.extend(
            build_history(parsed_history)
        )

        user_message = message.strip()

        # ------------------------------------------
        # IMAGE UPLOAD
        # ------------------------------------------

        if is_image:
            mime_type = IMAGE_TYPES[extension]

            encoded_image = base64.b64encode(
                file_bytes
            ).decode("utf-8")

            image_data_url = (
                f"data:{mime_type};base64,{encoded_image}"
            )

            if not user_message:
                user_message = (
                    "Please examine this image and "
                    "explain what you can see."
                )

            messages.append({
                "role": "user",
                "content": [
                    {
                        "type": "text",
                        "text": user_message
                    },
                    {
                        "type": "image_url",
                        "image_url": {
                            "url": image_data_url
                        }
                    }
                ]
            })

            reply = get_groq_reply(
                messages,
                model="qwen/qwen3.8-27b"
            )

        # ------------------------------------------
        # PDF UPLOAD
        # ------------------------------------------

        elif extension == ".pdf":
            try:
                pdf = PdfReader(
                    io.BytesIO(file_bytes)
                )

                if pdf.is_encrypted:
                    raise HTTPException(
                        status_code=400,
                        detail=(
                            "Password-protected PDFs "
                            "are not supported."
                        )
                    )

                if len(pdf.pages) > 30:
                    raise HTTPException(
                        status_code=400,
                        detail=(
                            "Please upload a PDF containing "
                            "no more than 30 pages."
                        )
                    )

                extracted_pages = []

                for page_number, page in enumerate(
                    pdf.pages,
                    start=1
                ):
                    page_text = page.extract_text() or ""

                    if page_text.strip():
                        extracted_pages.append(
                            f"Page {page_number}:\n{page_text}"
                        )

                document_text = "\n\n".join(
                    extracted_pages
                )

            except HTTPException:
                raise

            except Exception:
                logging.exception("PDF reading failed")

                raise HTTPException(
                    status_code=400,
                    detail=(
                        "This PDF could not be opened. "
                        "Please check the file."
                    )
                )

            if not document_text.strip():
                raise HTTPException(
                    status_code=422,
                    detail=(
                        "No selectable text was found "
                        "in this PDF. OCR support is "
                        "needed for scanned PDFs."
                    )
                )

            document_text = document_text[:60000]

            if not user_message:
                user_message = (
                    "Please read this PDF and "
                    "give me a useful summary."
                )

            messages.append({
                "role": "user",
                "content": (
                    user_message
                    + "\n\nExtracted PDF text:\n\n"
                    + document_text
                )
            })

            reply = get_ai_reply(
                messages,
                model="openai/gpt-oss-20b"
            )

        # ------------------------------------------
        # WORD DOCUMENT UPLOAD
        # ------------------------------------------

        elif extension == ".docx":
            try:
                document = Document(
                    io.BytesIO(file_bytes)
                )

                extracted_parts = []

                for paragraph in document.paragraphs:
                    text_value = paragraph.text.strip()

                    if text_value:
                        extracted_parts.append(text_value)

                for table in document.tables:
                    for row in table.rows:
                        cells = [
                            cell.text.strip()
                            for cell in row.cells
                        ]

                        extracted_parts.append(
                            " | ".join(cells)
                        )

                document_text = "\n\n".join(
                    extracted_parts
                )

            except Exception:
                logging.exception(
                    "Word document reading failed"
                )

                raise HTTPException(
                    status_code=400,
                    detail=(
                        "This Word document could not "
                        "be opened. Please check the file."
                    )
                )

            if not document_text.strip():
                raise HTTPException(
                    status_code=422,
                    detail=(
                        "No readable text was found "
                        "in this Word document."
                    )
                )

            document_text = document_text[:60000]

            if not user_message:
                user_message = (
                    "Please read this Word document "
                    "and summarize it."
                )

            messages.append({
                "role": "user",
                "content": (
                    user_message
                    + "\n\nWord document text:\n\n"
                    + document_text
                )
            })

            reply = get_ai_reply(
                messages,
                model="openai/gpt-oss-20b"
            )

        # ------------------------------------------
        # TXT AND MARKDOWN UPLOAD
        # ------------------------------------------

        elif extension in (".txt", ".md"):
            try:
                document_text = file_bytes.decode(
                    "utf-8-sig"
                )

            except UnicodeDecodeError:
                raise HTTPException(
                    status_code=400,
                    detail=(
                        "This text document must "
                        "use UTF-8 encoding."
                    )
                )

            document_text = document_text[:60000]

            if not user_message:
                user_message = (
                    "Please read this document "
                    "and summarize it."
                )

            messages.append({
                "role": "user",
                "content": (
                    user_message
                    + "\n\nDocument text:\n\n"
                    + document_text
                )
            })

            reply = get_ai_reply(
                messages,
                model="openai/gpt-oss-20b"
            )

        else:
            raise HTTPException(
                status_code=400,
                detail=(
                    "Unsupported file. Upload JPG, PNG, "
                    "WEBP, PDF, DOCX, TXT or MD."
                )
            )

        return {
            "reply": reply,
            "filename": file.filename,
            "file_type": extension.lstrip(".")
        }

    except HTTPException:
        raise

    except Exception:
        logging.exception(
            "Mr.Update attachment processing failed"
        )

        raise HTTPException(
            status_code=500,
            detail=(
                "Sorry, I could not process that "
                "attachment. Please try again."
            )
        )

    finally:
        await file.close()

# --------------------------------------------------
# SUBSCRIPTION INFORMATION
# --------------------------------------------------

@app.get("/subscription/plans")
def subscription_plans():
    return {
        "currency": "UGX",
        "trial": {
            "hours": 24,
            "price": 0
        },
        "plans": PLANS
    }


# --------------------------------------------------
# ACCOUNT INFORMATION
# --------------------------------------------------

@app.get("/auth/me")
def account_information(
    customer: Customer = Depends(current_customer)
):
    return {
        "uid": customer.uid,
        "email": customer.email
    }


# --------------------------------------------------
# SUBSCRIPTION STATUS
# --------------------------------------------------

@app.get("/subscription/status")
def subscription_status(
    customer: Customer = Depends(current_customer)
):
    if has_permanent_owner_access(customer):
        return {
            "trial_used": customer.trial_used,
            "active": True,
            "owner": True,
            "permanent": True,
            "expires_at": None
        }

    now = utc_now()
    expiry = customer.subscription_expires_at

    if expiry and expiry.tzinfo is None:
        expiry = expiry.replace(
            tzinfo=timezone.utc
        )

    active = bool(
        expiry and expiry > now
    )

    return {
        "trial_used": customer.trial_used,
        "active": active,
        "owner": False,
        "permanent": False,
        "expires_at": (
            expiry.isoformat()
            if expiry else None
        )
    }


# --------------------------------------------------
# FREE TRIAL
# --------------------------------------------------

@app.post("/subscription/trial")
def start_trial(
    customer: Customer = Depends(current_customer),
    db: Session = Depends(get_db)
):
    if has_permanent_owner_access(customer):
        return {
            "success": True,
            "owner": True,
            "permanent": True,
            "active": True,
            "message": "Owner has permanent access."
        }

    now = utc_now()

    if customer.trial_used:
        raise HTTPException(
            status_code=409,
            detail="Your free trial has already been used."
        )

    expiry = customer.subscription_expires_at

    if expiry and expiry.tzinfo is None:
        expiry = expiry.replace(
            tzinfo=timezone.utc
        )

    if expiry and expiry > now:
        raise HTTPException(
            status_code=409,
            detail="You already have active access."
        )

    customer.trial_used = True

    customer.subscription_expires_at = (
        now + timedelta(hours=24)
    )

    db.commit()

    return {
        "success": True,
        "trial_hours": 24,
        "expires_at": (
            customer.subscription_expires_at.isoformat()
        )
    }
# --------------------------------------------------
# MORZEPAY CHECKOUT
# --------------------------------------------------

def create_morzepay_checkout(payload, reference):
    if not morzepay_key:
        raise HTTPException(
            status_code=500,
            detail="Morzepay API key is not configured."
        )

    checkout_request = URLRequest(
        "https://morzepay.com/v1/checkout/sessions",
        data=json.dumps(payload).encode("utf-8"),
        headers={
            "Authorization": f"Bearer {morzepay_key}",
            "Content-Type": "application/json",
            "Idempotency-Key": reference
        },
        method="POST"
    )

    try:
        with urlopen(
            checkout_request,
            timeout=25
        ) as response:
            result = json.loads(
                response.read().decode("utf-8")
            )

    except HTTPError as error:
        error_body = error.read().decode(
            "utf-8",
            errors="replace"
        )

        logging.error(
            "Morzepay checkout error: %s",
            error_body[:1000]
        )

        raise HTTPException(
            status_code=502,
            detail="Morzepay could not create the payment page."
        )

    except (URLError, TimeoutError):
        logging.exception(
            "Morzepay connection failed"
        )

        raise HTTPException(
            status_code=502,
            detail="Could not connect to Morzepay."
        )

    except Exception:
        logging.exception(
            "Invalid Morzepay checkout response"
        )

        raise HTTPException(
            status_code=502,
            detail="Morzepay returned an invalid response."
        )

    if (
        not isinstance(result, dict)
        or not result.get("success")
        or not isinstance(result.get("data"), dict)
    ):
        raise HTTPException(
            status_code=502,
            detail="Morzepay returned an invalid checkout response."
        )

    checkout = result["data"]

    if not checkout.get("id") or not checkout.get("url"):
        raise HTTPException(
            status_code=502,
            detail="Morzepay checkout details are incomplete."
        )

    return checkout


# --------------------------------------------------
# CREATE SUBSCRIPTION PAYMENT
# --------------------------------------------------

@app.post("/subscription/checkout")
def subscription_checkout(
    request: CheckoutRequest,
    customer: Customer = Depends(current_customer),
    db: Session = Depends(get_db)
):
    if has_permanent_owner_access(customer):
        return {
            "success": True,
            "owner": True,
            "permanent": True,
            "active": True,
            "message": (
                "Owner has permanent access. "
                "No payment is required."
            )
        }

    plan = PLANS.get(request.plan_code)

    if not plan:
        raise HTTPException(
            status_code=400,
            detail="Invalid subscription plan."
        )

    order_id = uuid.uuid4().hex
    reference = "sub_" + uuid.uuid4().hex

    order = PaymentOrder(
        id=order_id,
        uid=customer.uid,
        reference=reference,
        plan_code=request.plan_code,
        days=plan["days"],
        amount=Decimal(str(plan["price"])),
        status="pending"
    )

    db.add(order)
    db.commit()

    base_url = (
        "https://mr-update-assistant-ai.onrender.com"
    )

    payload = {
        "title": (
            "Mr.Update AI Studio - "
            + plan["name"]
        ),

        "line_items": [
            {
                "description": (
                    plan["name"] + " subscription"
                ),
                "quantity": 1,
                "unit_amount": plan["price"]
            }
        ],

        "reference": reference,

        "success_url": (
            base_url
            + "/payment/return?session={CHECKOUT_SESSION_ID}"
        ),

        "cancel_url": (
            base_url + "/payment/cancelled"
        ),

        "fee_bearer": "customer",
        "expires_in_minutes": 1440,

        "metadata": {
            "order_id": order_id,
            "firebase_uid": customer.uid,
            "plan_code": request.plan_code,
            "plan_days": plan["days"]
        }
    }

    customer_details = {}

    if customer.email:
        customer_details["email"] = customer.email

    if request.phone:
        customer_details["phone"] = request.phone

    if customer_details:
        payload["customer"] = customer_details

    try:
        checkout = create_morzepay_checkout(
            payload,
            reference
        )

        order.checkout_session_id = checkout["id"]
        db.commit()

        return {
            "success": True,
            "checkout_url": checkout["url"],
            "session_id": checkout["id"],
            "amount": plan["price"],
            "currency": "UGX",
            "fee_bearer": "customer"
        }

    except Exception:
        db.rollback()

        failed_order = db.query(
            PaymentOrder
        ).filter(
            PaymentOrder.id == order_id
        ).first()

        if failed_order:
            failed_order.status = "checkout_error"
            db.commit()

        raise
      # --------------------------------------------------
# PAYMENT RETURN PAGE
# --------------------------------------------------

@app.get("/payment/return")
def payment_return(session: str = ""):
    if not session.strip():
        return {
            "success": False,
            "status": "missing_session",
            "message": (
                "Payment session was not provided. "
                "Please check your payment status in the app."
            )
        }

    return {
        "success": True,
        "status": "payment_processing",
        "message": (
            "Thank you. Your payment is being verified. "
            "Your subscription will activate after "
            "the payment provider confirms it."
        )
    }


# --------------------------------------------------
# PAYMENT CANCELLED PAGE
# --------------------------------------------------

@app.get("/payment/cancelled")
def payment_cancelled():
    return {
        "success": False,
        "status": "cancelled",
        "message": (
            "Payment was cancelled. "
            "No subscription has been activated."
        )
    }
  # --------------------------------------------------
# MORZEPAY WEBHOOK SIGNATURE VERIFICATION
# --------------------------------------------------

WEBHOOK_TOLERANCE_SECONDS = 300


def verify_morzepay_signature(
    payload: bytes,
    signature_header: str
):
    if not webhook_secret:
        raise HTTPException(
            status_code=500,
            detail="Morzepay webhook secret is not configured."
        )

    if not signature_header:
        raise HTTPException(
            status_code=401,
            detail="Missing payment signature."
        )

    signature_parts = {}

    for part in signature_header.split(","):
        if "=" in part:
            key, value = part.strip().split("=", 1)
            signature_parts[key] = value

    timestamp = signature_parts.get("t")
    received_signature = signature_parts.get("v1")

    if not timestamp or not received_signature:
        raise HTTPException(
            status_code=401,
            detail="Invalid payment signature format."
        )

    try:
        timestamp_value = int(timestamp)
    except ValueError:
        raise HTTPException(
            status_code=401,
            detail="Invalid payment timestamp."
        )

    if abs(time.time() - timestamp_value) > WEBHOOK_TOLERANCE_SECONDS:
        raise HTTPException(
            status_code=401,
            detail="Payment signature has expired."
        )

    signed_payload = (
        timestamp.encode("utf-8")
        + b"."
        + payload
    )

    expected_signature = hmac.new(
        webhook_secret.encode("utf-8"),
        signed_payload,
        hashlib.sha256
    ).hexdigest()

    if not hmac.compare_digest(
        expected_signature,
        received_signature
    ):
        raise HTTPException(
            status_code=401,
            detail="Payment signature verification failed."
        )


# --------------------------------------------------
# MORZEPAY PAYMENT WEBHOOK
# --------------------------------------------------

@app.post("/webhooks/morzepay")
async def morzepay_webhook(
    request: Request,
    signature: str = Header(
        None,
        alias="Morzepay-Signature"
    ),
    db: Session = Depends(get_db)
):
    raw_body = await request.body()

    verify_morzepay_signature(
        raw_body,
        signature
    )

    try:
        event = json.loads(raw_body.decode("utf-8"))

    except Exception:
        raise HTTPException(
            status_code=400,
            detail="Invalid webhook JSON."
        )

    if not isinstance(event, dict):
        raise HTTPException(
            status_code=400,
            detail="Invalid webhook event."
        )

    event_id = event.get("id")
    event_name = event.get("event", "unknown")

    if event_name == "ping":
        return {
            "success": True,
            "message": "Webhook connection successful."
        }

    if (
        not isinstance(event_id, str)
        or not event_id.strip()
        or len(event_id) > 128
    ):
        raise HTTPException(
            status_code=400,
            detail="Missing or invalid webhook event ID."
        )

    existing_event = db.query(
        WebhookEvent
    ).filter(
        WebhookEvent.id == event_id
    ).first()

    if existing_event:
        return {
            "success": True,
            "duplicate": True,
            "message": "Webhook event already processed."
        }

    # --------------------------------------------------
    # IGNORE UNRELATED VERIFIED EVENTS
    # --------------------------------------------------

    if event_name != "checkout.session.completed":
        db.add(
            WebhookEvent(
                id=event_id,
                event_name=event_name
            )
        )

        db.commit()

        return {
            "success": True,
            "ignored": True,
            "event": event_name
        }

    # --------------------------------------------------
    # READ COMPLETED CHECKOUT DETAILS
    # --------------------------------------------------

    data = event.get("data")

    if not isinstance(data, dict):
        raise HTTPException(
            status_code=400,
            detail="Missing checkout payment data."
        )

    if data.get("status") != "complete":
        raise HTTPException(
            status_code=400,
            detail="Payment is not marked as complete."
        )

    if data.get("livemode") is True:
        raise HTTPException(
            status_code=400,
            detail="Live payment events are not enabled yet."
        )

    metadata = data.get("metadata")

    if not isinstance(metadata, dict):
        raise HTTPException(
            status_code=400,
            detail="Payment metadata is missing."
        )

    reference = data.get("reference")
    firebase_uid = metadata.get("firebase_uid")
    order_id = metadata.get("order_id")
    checkout_session_id = data.get("id")
    transaction_id = data.get("transaction_id")

    if not all([
        reference,
        firebase_uid,
        order_id,
        checkout_session_id
    ]):
        raise HTTPException(
            status_code=400,
            detail="Payment verification details are incomplete."
        )

    if not isinstance(reference, str):
        raise HTTPException(
            status_code=400,
            detail="Invalid payment reference."
        )

    if not isinstance(firebase_uid, str):
        raise HTTPException(
            status_code=400,
            detail="Invalid customer reference."
        )

    if not isinstance(order_id, str):
        raise HTTPException(
            status_code=400,
            detail="Invalid payment order ID."
        )

    if not isinstance(checkout_session_id, str):
        raise HTTPException(
            status_code=400,
            detail="Invalid checkout session ID."
        )

    if transaction_id is not None:
        if not isinstance(transaction_id, str):
            raise HTTPException(
                status_code=400,
                detail="Invalid transaction ID."
            )

        if len(transaction_id) > 128:
            raise HTTPException(
                status_code=400,
                detail="Transaction ID is too long."
            )

    # --------------------------------------------------
    # VERIFY CURRENCY AND AMOUNT
    # --------------------------------------------------

    currency = data.get("currency")

    if currency != "UGX":
        raise HTTPException(
            status_code=400,
            detail="Unexpected payment currency."
        )

    try:
        paid_amount = Decimal(
            str(data.get("amount_total"))
        )

        if not paid_amount.is_finite():
            raise InvalidOperation()

    except (InvalidOperation, TypeError, ValueError):
        raise HTTPException(
            status_code=400,
            detail="Invalid payment amount."
        )

    # --------------------------------------------------
    # VERIFY PAYMENT ORDER
    # --------------------------------------------------

    try:
        order = db.query(
            PaymentOrder
        ).filter(
            PaymentOrder.reference == reference
        ).with_for_update().first()

        if order is None:
            raise HTTPException(
                status_code=404,
                detail="Payment order was not found."
            )

        if order.id != order_id:
            raise HTTPException(
                status_code=400,
                detail="Payment order ID does not match."
            )

        if order.uid != firebase_uid:
            raise HTTPException(
                status_code=400,
                detail="Payment customer does not match."
            )

        if order.checkout_session_id != checkout_session_id:
            raise HTTPException(
                status_code=400,
                detail="Checkout session does not match."
            )

        if paid_amount != Decimal(str(order.amount)):
            raise HTTPException(
                status_code=400,
                detail="Payment amount does not match the order."
            )

        if order.status == "paid":
            db.add(
                WebhookEvent(
                    id=event_id,
                    event_name=event_name
                )
            )

            db.commit()

            return {
                "success": True,
                "already_paid": True
            }

        if order.status != "pending":
            raise HTTPException(
                status_code=409,
                detail="This payment order is not pending."
            )

        # --------------------------------------------------
        # ACTIVATE SUBSCRIPTION
        # --------------------------------------------------

        customer = db.query(
            Customer
        ).filter(
            Customer.uid == order.uid
        ).with_for_update().first()

        if customer is None:
            raise HTTPException(
                status_code=404,
                detail="Customer account was not found."
            )

        now = utc_now()

        current_expiry = customer.subscription_expires_at

        if current_expiry and current_expiry.tzinfo is None:
            current_expiry = current_expiry.replace(
                tzinfo=timezone.utc
            )

        subscription_start = now

        if current_expiry and current_expiry > now:
            subscription_start = current_expiry

        customer.subscription_expires_at = (
            subscription_start
            + timedelta(days=order.days)
        )

        order.status = "paid"
        order.transaction_id = transaction_id
        order.paid_at = now

        db.add(
            WebhookEvent(
                id=event_id,
                event_name=event_name
            )
        )

        db.commit()

        logging.info(
            "Subscription activated: order=%s customer=%s",
            order.id,
            customer.uid
        )

        return {
            "success": True,
            "message": "Payment verified and subscription activated."
        }

    except HTTPException:
        db.rollback()
        raise

    except Exception:
        db.rollback()

        logging.exception(
            "Morzepay webhook processing failed"
        )

        raise HTTPException(
            status_code=500,
            detail="Payment webhook processing failed."
        )
