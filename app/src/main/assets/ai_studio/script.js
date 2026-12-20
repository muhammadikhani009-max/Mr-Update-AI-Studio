
const navButtons = document.querySelectorAll(".nav-btn");
const pages = document.querySelectorAll(".page");
const pageTitle = document.getElementById("pageTitle");
const sidebar = document.querySelector(".sidebar");
const menuToggle = document.getElementById("menuToggle");

const pageNames = {
    chat: "AI Chat",
    image: "AI Image",
    video: "AI Video",
    "image-video": "Image to Video",
    scripts: "Script Generator",
    upload: "Upload",
    history: "History",
    settings: "Settings"
};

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

    pageTitle.textContent = pageNames[pageId] || "AI Studio";

    sidebar.classList.remove("open");
}

navButtons.forEach(button => {
    button.addEventListener("click", () => {
        showPage(button.dataset.page);
    });
});

menuToggle.addEventListener("click", () => {
    sidebar.classList.toggle("open");
});

// Theme settings
const themeSelect = document.getElementById("themeSelect");

const savedTheme = localStorage.getItem("mrUpdateTheme") || "dark";

document.body.classList.toggle("light-theme", savedTheme === "light");
themeSelect.value = savedTheme;

themeSelect.addEventListener("change", () => {
    const theme = themeSelect.value;

    document.body.classList.toggle("light-theme", theme === "light");

    localStorage.setItem("mrUpdateTheme", theme);
});

// Creation history
const historyList = document.getElementById("historyList");

function saveHistory(type, prompt) {
    const history = JSON.parse(
        localStorage.getItem("mrUpdateHistory") || "[]"
    );

    history.unshift({
        type: type,
        prompt: prompt,
        date: new Date().toLocaleString()
    });

    localStorage.setItem(
        "mrUpdateHistory",
        JSON.stringify(history.slice(0, 50))
    );

    displayHistory();
}

function displayHistory() {
    const history = JSON.parse(
        localStorage.getItem("mrUpdateHistory") || "[]"
    );

    if (history.length === 0) {
        historyList.textContent = "No creations yet.";
        return;
    }

    historyList.innerHTML = "";

    history.forEach(item => {
        const entry = document.createElement("div");
        entry.className = "history-entry";

        const heading = document.createElement("strong");
        heading.textContent = item.type;

        const description = document.createElement("p");
        description.textContent = item.prompt;

        const date = document.createElement("small");
        date.textContent = item.date;

        entry.append(heading, description, date);
        historyList.appendChild(entry);
    });
}

displayHistory();

// Temporary feature status
function showPending(resultId, message) {
    const result = document.getElementById(resultId);
    result.textContent = message;
}


// AI Chat - Firebase authenticated Render connection

let studioHistory = [];

window.onStudioToken = async function(token) {
    const result = document.getElementById("chatMessages");
    const input = document.getElementById("chatPrompt");

    if (!token) {
        result.textContent = "Authentication failed. Please sign in again.";
        return;
    }

    const message = window.pendingStudioMessage;
    if (!message) return;

    result.textContent = "Ms.Update is thinking...";

    try {
        const response = await fetch(
            "https://mr-update-assistant-ai.onrender.com/chat",
            {
                method: "POST",
                headers: {
                    "Content-Type": "application/json",
                    "Authorization": "Bearer " + token
                },
                body: JSON.stringify({
                    message: message,
                    history: studioHistory.slice(-20)
                })
            }
        );

        const data = await response.json();

        if (!response.ok) {
            throw new Error(data.detail || "Chat request failed.");
        }

        if (!data.reply) {
            throw new Error("The server returned no reply.");
        }

        studioHistory.push(
            { role: "user", content: message },
            { role: "assistant", content: data.reply }
        );

        result.textContent = "You: " + message + "\n\nMs.Update: " + data.reply;

        input.value = "";
        window.pendingStudioMessage = null;

    } catch (error) {
        result.textContent = "Error: " + error.message;
    }
};

document.getElementById("sendChat").addEventListener("click", () => {
    const input = document.getElementById("chatPrompt");
    const message = input.value.trim();
    const result = document.getElementById("chatMessages");

    if (!message) {
        result.textContent = "Please enter a message.";
        return;
    }

    if (!window.AndroidBridge) {
        result.textContent = "Android connection is unavailable.";
        return;
    }

    window.pendingStudioMessage = message;
    result.textContent = "Connecting to Ms.Update...";

    AndroidBridge.getFirebaseToken("window.onStudioToken");
});


// AI Image
document.getElementById("generateImage").addEventListener("click", () => {
    const prompt = document.getElementById("imagePrompt").value.trim();

    if (!prompt) {
        showPending("imageResult", "Please describe the image.");
        return;
    }

    showPending(
        "imageResult",
        "AI Image generation backend is not connected yet."
    );

    saveHistory("AI Image", prompt);
});

// AI Video
document.getElementById("generateVideo").addEventListener("click", () => {
    const prompt = document.getElementById("videoPrompt").value.trim();

    if (!prompt) {
        showPending("videoResult", "Please describe the video.");
        return;
    }

    showPending(
        "videoResult",
        "AI Video generation backend is not connected yet."
    );

    saveHistory("AI Video", prompt);
});

// Image to Video
document.getElementById("animateImage").addEventListener("click", () => {
    const image = document.getElementById("animationImage").files[0];
    const prompt = document.getElementById("animationPrompt").value.trim();

    if (!image) {
        showPending("animationResult", "Please select an image first.");
        return;
    }

    if (!prompt) {
        showPending("animationResult", "Please describe the movement.");
        return;
    }

    showPending(
        "animationResult",
        "Image to Video backend is not connected yet."
    );

    saveHistory("Image to Video", prompt);
});

// Script Generator
document.getElementById("generateScript").addEventListener("click", () => {
    const prompt = document.getElementById("scriptPrompt").value.trim();

    if (!prompt) {
        showPending("scriptResult", "Please enter a script topic.");
        return;
    }

    showPending(
        "scriptResult",
        "Script Generator backend is not connected yet."
    );

    saveHistory("Script Generator", prompt);
});

// File Upload
document.getElementById("fileUpload").addEventListener("change", event => {
    const file = event.target.files[0];

    if (!file) return;

    const result = document.getElementById("uploadResult");

    result.textContent =
        "Selected file: " + file.name +
        " (" + Math.round(file.size / 1024) + " KB)";
});
