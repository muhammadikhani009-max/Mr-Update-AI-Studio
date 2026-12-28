"""AI video from text, or from a picture and text, using fal.ai."""
import base64
import logging
import os
import time

import httpx
from fastapi import Depends, File, Form, HTTPException, UploadFile
from fastapi.responses import Response

from coins import enabled as coins_enabled

# Set these in Render if fal.ai uses different names
TEXT_MODEL = os.getenv("FAL_TEXT_MODEL", "minimax/h3-max-turbo/text-to-video")
IMAGE_MODEL = os.getenv("FAL_IMAGE_MODEL", "minimax/h3-max-turbo/image-to-video")
WAIT_SECONDS = 300


def generate(prompt, picture=None, picture_type=None, transport=None):
    key = os.getenv("FAL_KEY")
    if not key:
        raise HTTPException(503, "AI video is not set up yet.")

    body = {"prompt": prompt, "duration": 5, "resolution": "768P"}
    model = TEXT_MODEL
    if picture:
        model = IMAGE_MODEL
        encoded = base64.b64encode(picture).decode()
        body["image_url"] = f"data:{picture_type};base64,{encoded}"

    headers = {"Authorization": f"Key {key}"}
    try:
        with httpx.Client(timeout=60, transport=transport) as client:
            start = client.post(f"https://queue.fal.run/{model}", json=body, headers=headers)
            start.raise_for_status()
            job = start.json()

            deadline = time.monotonic() + WAIT_SECONDS
            while True:
                status = client.get(job["status_url"], headers=headers)
                status.raise_for_status()
                if status.json().get("status") == "COMPLETED":
                    break
                if time.monotonic() > deadline:
                    client.put(job["cancel_url"], headers=headers)
                    raise HTTPException(504, "The video took too long. Try again later.")
                time.sleep(3)

            result = client.get(job["response_url"], headers=headers)
            result.raise_for_status()
            # No key is sent to the download address
            video = client.get(result.json()["video"]["url"], follow_redirects=True)
            video.raise_for_status()
            return video.content
    except HTTPException:
        raise
    except Exception:
        logging.exception("fal.ai video failed")
        raise HTTPException(502, "Could not make the video. Try again.")


def setup_ai_video(app, charge, current_customer, is_owner):
    used_today = {}

    @app.post("/video/ai", dependencies=[charge("ai_video")])
    def ai_video(
        prompt: str = Form(..., min_length=3, max_length=1000),
        picture: UploadFile = File(None),
        customer=Depends(current_customer)
    ):
        # Every AI video costs money, so only the owner can use it until coins are on
        if not coins_enabled() and not is_owner(customer):
            raise HTTPException(403, "AI video is coming soon.")

        data = None
        if picture is not None:
            if picture.content_type not in ("image/jpeg", "image/png"):
                raise HTTPException(400, "Choose a JPG or PNG picture.")
            data = picture.file.read(5 * 1024 * 1024 + 1)
            if len(data) > 5 * 1024 * 1024:
                raise HTTPException(413, "The picture limit is 5 MB.")

        day = time.strftime("%Y-%m-%d")
        last, count = used_today.get(customer.uid, (day, 0))
        count = count if last == day else 0
        if count >= int(os.getenv("AI_VIDEO_DAILY_LIMIT", "5")):
            raise HTTPException(429, "Daily AI video limit reached.")

        video = generate(prompt, data, picture.content_type if data else None)
        used_today[customer.uid] = (day, count + 1)
        return Response(content=video, media_type="video/mp4")
