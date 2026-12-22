
document.addEventListener("DOMContentLoaded", () => {
    const navButtons = document.querySelectorAll(".nav-btn");
    const pages = document.querySelectorAll(".page");
    const pageTitle = document.getElementById("pageTitle");
    const sidebar = document.querySelector(".sidebar");
    const menuToggle = document.getElementById("menuToggle");

    const titles = {
        chat: "AI Chat",
        image: "AI Image Generator",
        video: "AI Video Generator",
        "image-video": "Image to Video",
        scripts: "Script Generator",
        upload: "Upload Files",
        history: "Creation History",
        settings: "Studio Settings"
    };

    // SINGLE-PAGE NAVIGATION
    function showPage(pageId) {
        pages.forEach(page => {
            page.classList.toggle("active", page.id === pageId);
        });

        navButtons.forEach(button => {
            button.classList.toggle(
                "active",
                button.dataset.page === pageId
            );
        });

        pageTitle.textContent = titles[pageId] || "AI Studio";

        sidebar.classList.remove("open");
    }

    window.showStudioChat = function() {
        showPage("chat");
    };

    navButtons.forEach(button => {
        button.addEventListener("click", () => {
            showPage(button.dataset.page);
        });
    });

    // MOBILE SIDEBAR
    menuToggle.addEventListener("click", () => {
        sidebar.classList.toggle("open");
    });

    // CLOSE SIDEBAR WHEN CLICKING OUTSIDE
    document.addEventListener("click", event => {
        if (
            sidebar.classList.contains("open") &&
            !sidebar.contains(event.target) &&
            !menuToggle.contains(event.target)
        ) {
            sidebar.classList.remove("open");
        }
    });

    // THEME SETTINGS
    const themeSelect = document.getElementById("themeSelect");

    const savedTheme = localStorage.getItem("mrUpdateTheme") || "dark";

    function applyTheme(theme) {
        document.body.classList.toggle(
            "light-theme",
            theme === "light"
        );

        themeSelect.value = theme;

        localStorage.setItem("mrUpdateTheme", theme);
    }

    applyTheme(savedTheme);

    themeSelect.addEventListener("change", () => {
        applyTheme(themeSelect.value);
    });

    // CREATION HISTORY
    function saveHistory(type, prompt, status) {
        let history = JSON.parse(
            localStorage.getItem("mrUpdateHistory") || "[]"
        );

        history.unshift({
            type,
            prompt,
            status,
            date: new Date().toLocaleString()
        });

        history = history.slice(0, 50);

        localStorage.setItem(
            "mrUpdateHistory",
            JSON.stringify(history)
        );

        renderHistory();
    }

    function renderHistory() {
        const historyList = document.getElementById("historyList");

        const history = JSON.parse(
            localStorage.getItem("mrUpdateHistory") || "[]"
        );

        if (history.length === 0) {
            historyList.textContent = "No creations yet.";
            return;
        }

        historyList.replaceChildren();

        history.forEach(item => {
            const entry = document.createElement("div");
            entry.style.padding = "12px";
            entry.style.borderBottom = "1px solid var(--border)";

            const heading = document.createElement("strong");
            heading.textContent = item.type;

            const description = document.createElement("p");
            description.textContent = item.prompt;

            const status = document.createElement("small");
            status.textContent = item.status + " • " + item.date;

            entry.append(heading, description, status);
            historyList.appendChild(entry);
        });
    }

    renderHistory();

    // FILE UPLOAD PREVIEW
    const fileUpload = document.getElementById("fileUpload");
    const uploadResult = document.getElementById("uploadResult");

    fileUpload.addEventListener("change", () => {
        const file = fileUpload.files[0];

        uploadResult.replaceChildren();

        if (!file) return;

        const message = document.createElement("p");
        message.textContent =
            "Selected: " + file.name +
            " (" + Math.round(file.size / 1024) + " KB)";

        uploadResult.appendChild(message);

        if (file.type.startsWith("image/")) {
            const preview = document.createElement("img");
            preview.alt = "Selected image preview";
            preview.style.maxWidth = "100%";

            const reader = new FileReader();

            reader.onload = () => {
                preview.src = reader.result;
                uploadResult.appendChild(preview);
            };

            reader.readAsDataURL(file);
        }
    });

    // INITIAL PAGE
    showPage("chat");

    // TEMPORARY PLACEHOLDER BUTTON HANDLERS
    // Real AI backend connections will be added separately.

    function showBackendMessage(resultId, message) {
        const result = document.getElementById(resultId);
        result.textContent = message;
    }

    
document.getElementById("sendChat").addEventListener("click", () => {
    const input = document.getElementById("chatPrompt");
    const prompt = input.value.trim();

    if (!prompt) {
        alert("Please enter a message.");
        return;
    }

    if (
        window.AndroidBridge &&
        typeof window.AndroidBridge.sendChat === "function"
    ) {
        addStudioMessage("You", prompt, true);
        input.value = "";

        window.AndroidBridge.sendChat(prompt);
    } else {
        showBackendMessage(
            "chatMessages",
            "Android connection is not available."
        );
    }
});

window.onStudioReply = function(reply) {
    addStudioMessage("Ms.Update", reply, false);
};

function addStudioMessage(name, message, isUser) {
    const container = document.getElementById("chatMessages");
    const bubble = document.createElement("div");

    bubble.className = isUser ? "user-message" : "assistant-message";
    bubble.textContent = name + ": " + message;

    container.appendChild(bubble);
    container.scrollTop = container.scrollHeight;
}
document.getElementById("generateImage").addEventListener("click", () => {
    const prompt = document.getElementById("imagePrompt").value.trim();

    if (!prompt) {
        alert("Please describe your image.");
        return;
    }

    showBackendMessage(
        "imageResult",
        "Image generation is not connected yet. Backend setup is required."
    );
});

document.getElementById("generateVideo").addEventListener("click", () => {
    const prompt = document.getElementById("videoPrompt").value.trim();

    if (!prompt) {
        alert("Please describe your video.");
        return;
    }

    showBackendMessage(
        "videoResult",
        "Video generation is not connected yet. Backend setup is required."
    );
});
  
document.getElementById("animateImage").addEventListener("click", () => {
    const file = document.getElementById("animationImage").files[0];
    const prompt = document.getElementById("animationPrompt").value.trim();

    if (!file || !prompt) {
        alert("Please select an image and describe the animation.");
        return;
    }

    showBackendMessage(
        "animationResult",
        "Image-to-video is not connected yet. Backend setup is required."
    );
});


    
document.getElementById("generateScript").addEventListener("click", () => {
    const prompt = document.getElementById("scriptPrompt").value.trim();

    if (!prompt) {
        alert("Please enter your script topic.");
        return;
    }

    showBackendMessage(
        "scriptResult",
        "Script generation will use the existing AI backend."
    );
});
});
document.addEventListener("DOMContentLoaded", () => {

    const backToAssistant = document.getElementById("backToAssistant");

    if (backToAssistant) {
        backToAssistant.addEventListener("click", () => {
            if (window.AndroidBridge) {
                AndroidBridge.backToAssistant();
            }
        });
    }

    const voiceAssistant = document.getElementById("voiceAssistant");
    if (voiceAssistant) {
        voiceAssistant.addEventListener("click", () => {
            if (window.AndroidBridge) AndroidBridge.startVoice();
        });
    }

    const stopVoice = document.getElementById("stopVoice");
    if (stopVoice) {
        stopVoice.addEventListener("click", () => {
            if (window.AndroidBridge) AndroidBridge.stopVoice();
        });
    }

    const attachFile = document.getElementById("attachFile");
    if (attachFile) {
        attachFile.addEventListener("click", () => {
            if (window.AndroidBridge) AndroidBridge.openAttachment();
        });
    }

    const studioSettings = document.getElementById("studioSettings");
if (studioSettings) {
    studioSettings.addEventListener("click", () => {
        if (window.AndroidBridge) AndroidBridge.openSettings();
    });
}

const studioLogout = document.getElementById("studioLogout");
if (studioLogout) {
    studioLogout.addEventListener("click", () => {
        if (window.AndroidBridge) AndroidBridge.logout();
    });
}

    const holdToRecord = document.getElementById("holdToRecord");

    if (holdToRecord) {
        holdToRecord.addEventListener("pointerdown", (event) => {
            event.preventDefault();
            if (window.AndroidBridge) AndroidBridge.startVoiceNote();
        });

        holdToRecord.addEventListener("pointerup", () => {
            if (window.AndroidBridge) AndroidBridge.finishVoiceNote();
        });

        holdToRecord.addEventListener("pointercancel", () => {
            if (window.AndroidBridge) AndroidBridge.finishVoiceNote();
        });

        holdToRecord.addEventListener("contextmenu", (event) => {
            event.preventDefault();
        });
    }

});
