(() => {
    "use strict";

    // Application state synchronized exclusively with the Java backend REST API
    const state = {
        trains: [],
        displayedTrains: [],
        trainListQuery: null,
        trainListRequest: 0,
        trainListLoading: false,
        trainListError: "",
        trainsViewMode: "cards",
        selectedTrainForDetails: null,
        selectedJourneyDate: "",
        passengers: [createEmptyPassenger()],
        pendingCancelPnr: null,
        currentCancelBooking: null,
        account: null,
        accountRevision: 0,
        sessionReady: false,
        afterSignIn: null,
        accountMode: "login"
    };

    const API_BASE = "/api";
    const accountSections = new Set(["book", "cancel", "pnr", "bookings"]);
    const seatCountFormat = new Intl.NumberFormat("en-IN");
    const seatPercentFormat = new Intl.NumberFormat("en-IN", { style: "percent", maximumFractionDigits: 1 });
    let initialAccountSession;

    // =======================================================
    // Initialization
    // =======================================================
    document.addEventListener("DOMContentLoaded", () => {
        initializeDates();
        bindNavigation();
        bindAccountEvents();
        bindHomeEvents();
        bindTrainsEvents();
        bindTrainDetailsEvents();
        bindBookingEvents();
        bindPnrEvents();
        bindCancelEvents();
        bindBookingsEvents();
        bindContactEvents();

        renderPassengerRows();
        loadInitialData();
        initialAccountSession = loadAccountSession();
        initialAccountSession.then(handleInitialHash);
    });

    function createEmptyPassenger() {
        return { name: "", age: "", gender: "Male", phoneNumber: "" };
    }

    function initializeDates() {
        const today = new Date().toISOString().split("T")[0];
        state.selectedJourneyDate = today;

        const heroDate = document.getElementById("heroDate");
        const bookDate = document.getElementById("bookJourneyDate");
        [heroDate, bookDate].forEach((el) => {
            if (el) {
                el.min = today;
                el.value = today;
            }
        });
    }

    async function loadInitialData() {
        await loadHomeCatalog();
        populateTrainSelect();
    }

    // =======================================================
    // HTTP API Helper
    // =======================================================
    async function apiRequest(path, options = {}) {
        const bookingRequest = /^\/bookings(?:\/|$)/.test(path);
        const revision = state.accountRevision;
        const { headers, ...requestOptions } = options;
        const requestHeaders = { "Content-Type": "application/json", ...headers };
        if (bookingRequest && state.account) requestHeaders["X-RailReserve-Account"] = String(state.account.id);
        const response = await fetch(`${API_BASE}${path}`, {
            ...requestOptions,
            headers: requestHeaders
        });

        let data = null;
        const text = await response.text();
        if (text) {
            try {
                data = JSON.parse(text);
            } catch (_) {
                data = null;
            }
        }

        if (bookingRequest && revision !== state.accountRevision) throw new DOMException("Account changed", "AbortError");
        if (bookingRequest && response.status === 401 && state.account) {
            const section = document.querySelector(".page-section.active")?.id.slice("section-".length);
            setAccount(null);
            if (accountSections.has(section)) {
                requireAccount(() => navigateTo(section), "Your sign-in ended. Sign in again to continue.");
            }
            throw new DOMException("Account changed", "AbortError");
        }
        if (!response.ok) {
            const message = (data && data.error) ? data.error : `Request failed (HTTP ${response.status})`;
            throw new Error(message);
        }

        setBackendOnline(true);
        return data;
    }

    function setBackendOnline(online) {
        const pill = document.getElementById("backendStatusPill");
        if (!pill) return;
        pill.classList.remove("online", "offline");
        pill.classList.add(online ? "online" : "offline");
        pill.innerHTML = `<span class="status-dot"></span> ${
            online ? "Booking system online" : "Booking system unavailable"
        }`;
    }

    // =======================================================
    // Navigation & Routing
    // =======================================================
    function bindNavigation() {
        const navMenu = document.getElementById("navMenu");
        const navToggle = document.getElementById("navToggle");

        document.querySelectorAll("[data-nav]").forEach((el) => {
            el.addEventListener("click", (e) => {
                e.preventDefault();
                if (el.hasAttribute("data-show-all-trains")) {
                    resetTrainFilters();
                    navigateTo("trains", true, null);
                } else {
                    navigateTo(el.dataset.nav);
                }
            });
        });

        if (navToggle && navMenu) {
            navToggle.addEventListener("click", () => {
                const isOpen = navMenu.classList.toggle("open");
                navToggle.setAttribute("aria-expanded", String(isOpen));
                if (!isOpen) navMenu.querySelector("details")?.removeAttribute("open");
            });

            navMenu.addEventListener("keydown", (event) => {
                if (event.key !== "Escape") return;

                const more = navMenu.querySelector("details[open]");
                if (more) {
                    more.open = false;
                    more.querySelector("summary")?.focus();
                } else if (navMenu.classList.contains("open")) {
                    navMenu.classList.remove("open");
                    navToggle.setAttribute("aria-expanded", "false");
                    navToggle.focus();
                }
            });
        }

        window.addEventListener("hashchange", handleInitialHash);
    }

    function handleInitialHash() {
        const hash = window.location.hash.slice(1).trim() || "home";
        const validSections = ["home", "trains", "train-details", "book", "cancel", "pnr", "bookings", "account", "contact"];
        if (validSections.includes(hash)) {
            navigateTo(hash, false);
        }
    }

    function navigateTo(section, updateHash = true, trainQuery = state.trainListQuery) {
        if (accountSections.has(section) && !requireAccount(() => navigateTo(section))) return;
        if (section !== "account") state.afterSignIn = null;
        const targetEl = document.getElementById(`section-${section}`);
        if (!targetEl) return;
        const wasActive = targetEl.classList.contains("active");

        document.querySelectorAll(".page-section").forEach((sec) => sec.classList.remove("active"));
        targetEl.classList.add("active");

        const navMenu = document.getElementById("navMenu");
        navMenu?.classList.remove("open");
        document.getElementById("navToggle")?.setAttribute("aria-expanded", "false");
        document.querySelectorAll(".navbar .nav-link[data-nav]").forEach((link) => {
            const target = link.dataset.nav;
            const isMatch = target === section || (section === "train-details" && target === "trains");
            link.classList.toggle("active", isMatch);
            if (isMatch) link.setAttribute("aria-current", "page");
            else link.removeAttribute("aria-current");
        });
        const more = navMenu?.querySelector("details");
        if (more) {
            more.open = false;
            more.classList.toggle("active", Boolean(more.querySelector('[aria-current="page"]')));
        }

        if (updateHash && window.location.hash !== `#${section}`) {
            window.history.pushState(null, "", `#${section}`);
        }
        if (updateHash && !wasActive) {
            const heading = targetEl.querySelector("h1");
            heading?.setAttribute("tabindex", "-1");
            heading?.focus({ preventScroll: true });
        }
        const reduceMotion = window.matchMedia("(prefers-reduced-motion: reduce)").matches;
        window.scrollTo({ top: 0, behavior: reduceMotion ? "instant" : "smooth" });

        // Fetch fresh data when entering key sections
        if (section === "trains") {
            loadTrainResults(trainQuery);
        } else if (section === "book") {
            refreshTrains().then(() => {
                populateTrainSelect();
                updateFarePreview();
            });
        } else if (section === "bookings") {
            loadAllBookings();
        } else if (section === "home" && !wasActive) {
            loadHomeCatalog();
        }
    }

    // =======================================================
    // Accounts
    // =======================================================
    async function loadAccountSession() {
        try {
            const { account } = await apiRequest("/auth/session");
            setAccount(account);
        } catch {
            setAccount(null);
        } finally {
            state.sessionReady = true;
        }
    }

    function requireAccount(resume, message = "Sign in to book or manage your tickets.") {
        if (!state.sessionReady) {
            initialAccountSession.then(resume);
            return false;
        }
        if (state.account) return true;
        state.afterSignIn = resume;
        setAccountMode("login");
        setAccountMessage("accountNotice", message);
        navigateTo("account");
        return false;
    }

    function bindAccountEvents() {
        document.getElementById("accountLoginMode").addEventListener("click", () => setAccountMode("login"));
        document.getElementById("accountRegisterMode").addEventListener("click", () => setAccountMode("register"));
        document.getElementById("accountAuthForm").addEventListener("submit", submitAccountForm);
        document.getElementById("accountSignOut").addEventListener("click", signOut);
    }

    function setAccountMessage(id, message) {
        const field = document.getElementById(id);
        field.textContent = message;
        field.classList.toggle("hidden", !message);
    }

    function setAccountMode(mode) {
        if (document.getElementById("accountAuthSubmit").disabled) return;
        state.accountMode = mode;
        setAccountMessage("accountError", "");
        renderAccount();
    }

    function renderAccount() {
        const signedIn = Boolean(state.account);
        const registering = state.accountMode === "register";
        const label = registering ? "Create account" : "Sign in";
        document.getElementById("accountNavLink").textContent = signedIn ? "Account" : "Sign in";
        document.getElementById("accountHeading").textContent = signedIn ? "Your account" : label;
        document.getElementById("accountIntro").hidden = signedIn;
        document.getElementById("accountAuthPanel").classList.toggle("hidden", signedIn);
        document.getElementById("accountProfilePanel").classList.toggle("hidden", !signedIn);
        document.getElementById("accountProfileEmail").textContent = state.account?.email ?? "";
        const password = document.getElementById("accountPassword");
        password.autocomplete = registering ? "new-password" : "current-password";
        password.minLength = registering ? 8 : 1;
        document.getElementById("accountPasswordHint").hidden = !registering;
        document.getElementById("accountAuthSubmit").textContent = label;

        for (const [id, current] of [["accountLoginMode", !registering], ["accountRegisterMode", registering]]) {
            const button = document.getElementById(id);
            button.classList.toggle("active", current);
            button.setAttribute("aria-pressed", String(current));
        }
    }

    function setAccount(account) {
        if (state.account?.id !== account?.id) {
            state.accountRevision += 1;
            clearPrivateViews();
        }
        state.account = account;
        if (account) setAccountMessage("accountNotice", "");
        renderAccount();
    }

    function clearPrivateViews() {
        closeCancelModal();
        state.currentCancelBooking = null;
        state.passengers = [createEmptyPassenger()];
        renderPassengerRows();
        for (const id of ["bookingConfirmationPanel", "cancelResultContainer", "pnrResultContainer", "myBookingsContainer", "toastContainer"]) {
            document.getElementById(id).replaceChildren();
        }
        for (const id of ["pnrInput", "cancelPnrInput", "homeQuickPnrInput", "bookTrainSelect"]) {
            document.getElementById(id).value = "";
        }
        for (const id of ["statTotalBookings", "statConfirmedBookings", "statWaitlistedBookings", "statCancelledBookings"]) {
            document.getElementById(id).textContent = "0";
        }
        document.getElementById("confirmBookingBtn").disabled = false;
        const confirmCancel = document.getElementById("confirmCancelModalBtn");
        confirmCancel.disabled = false;
        confirmCancel.textContent = "Confirm cancellation";
        document.getElementById("cancelModalMessage").textContent = "Confirm this cancellation.";
        document.getElementById("bookingConfirmationPanel").classList.add("hidden");
        document.getElementById("bookingWorkspace").classList.remove("hidden");
        document.getElementById("bookingFormError").classList.add("hidden");
        document.getElementById("claimBookingForm").reset();
        document.getElementById("claimBookingPanel").open = false;
        document.getElementById("claimBookingBtn").disabled = false;
        setAccountMessage("claimBookingError", "");
        updateSelectedTrainBanner();
        updateFarePreview();
    }

    async function submitAccountForm(event) {
        event.preventDefault();
        const button = document.getElementById("accountAuthSubmit");
        if (!state.sessionReady || state.account || button.disabled) return;
        const form = event.currentTarget;
        const password = document.getElementById("accountPassword");
        setAccountMessage("accountError", "");
        button.disabled = true;
        button.textContent = state.accountMode === "register" ? "Creating account…" : "Signing in…";
        try {
            const { account } = await apiRequest(`/auth/${state.accountMode}`, {
                method: "POST",
                body: JSON.stringify({ email: document.getElementById("accountEmail").value.trim(), password: password.value })
            });
            const resume = state.afterSignIn;
            state.afterSignIn = null;
            form.reset();
            setAccount(account);
            if (resume) resume();
            else navigateTo("bookings");
        } catch (err) {
            password.value = "";
            setAccountMessage("accountError", err.message);
            password.focus();
        } finally {
            button.disabled = false;
            renderAccount();
        }
    }

    async function signOut() {
        const button = document.getElementById("accountSignOut");
        button.disabled = true;
        setAccountMessage("accountError", "");
        try {
            await apiRequest("/auth/logout", { method: "POST" });
            setAccount(null);
            setAccountMode("login");
            navigateTo("account");
            setAccountMessage("accountNotice", "Signed out.");
            document.getElementById("accountEmail").focus();
        } catch (err) {
            setAccountMessage("accountError", err.message);
        } finally {
            button.disabled = false;
        }
    }

    // =======================================================
    // Home Page Events
    // =======================================================
    function bindHomeEvents() {
        const swapBtn = document.getElementById("swapStationsBtn");
        const heroSource = document.getElementById("heroSource");
        const heroDestination = document.getElementById("heroDestination");
        const heroForm = document.getElementById("heroSearchForm");
        const quickPnrForm = document.getElementById("homeQuickPnrForm");

        if (swapBtn) {
            swapBtn.addEventListener("click", () => {
                const temp = heroSource.value;
                heroSource.value = heroDestination.value;
                heroDestination.value = temp;
            });
        }

        if (heroForm) {
            heroForm.addEventListener("submit", (e) => {
                e.preventDefault();
                const source = heroSource.value.trim();
                const destination = heroDestination.value.trim();
                const journeyDate = document.getElementById("heroDate").value;

                showRouteFromHome(source, destination, journeyDate);
            });
        }

        if (quickPnrForm) {
            quickPnrForm.addEventListener("submit", (e) => {
                e.preventDefault();
                const pnr = document.getElementById("homeQuickPnrInput").value.trim();
                openPnrFromHome(pnr);
            });
        }
    }

    function openPnrFromHome(pnr) {
        if (!requireAccount(() => openPnrFromHome(pnr), "Sign in to look up your ticket.")) return;
        document.getElementById("pnrInput").value = pnr;
        navigateTo("pnr");
        lookupPnrStatus(pnr);
    }

    async function refreshTrains() {
        try {
            const trains = await apiRequest("/trains");
            state.trains = Array.isArray(trains) ? trains : [];
            return state.trains;
        } catch (err) {
            setBackendOnline(false);
            showToast(err.message, "error");
            return [];
        }
    }

    async function loadHomeCatalog() {
        await refreshTrains();
        populateStationDatalists();
        renderDynamicRouteChips();
        renderPopularTrainCards();
    }

    function populateStationDatalists() {
        for (const endpoint of ["source", "destination"]) {
            const labels = new Set(state.trains.flatMap((train) => [train[endpoint], stationLabel(train, endpoint)]));
            document.getElementById(`${endpoint}Options`).innerHTML = [...labels].sort()
                .map((label) => `<option value="${escapeHtml(label)}"></option>`).join("");
        }
    }

    function stationLabel(train, endpoint) {
        const name = train[`${endpoint}Station`] || train[endpoint];
        const code = train[`${endpoint}StationCode`];
        return code ? `${name} (${code})` : name;
    }

    function trainRouteLabel(train) {
        return `${stationLabel(train, "source")} → ${stationLabel(train, "destination")}`;
    }

    function searchTerminalLabel(train, endpoint, query) {
        const city = train[endpoint];
        return city.toLowerCase() === query.toLowerCase() ? city : stationLabel(train, endpoint);
    }

    function renderDynamicRouteChips() {
        const container = document.getElementById("dynamicRouteChips");
        if (!container) return;

        if (!state.trains.length) {
            container.innerHTML = `<p class="catalog-message">No routes available</p>`;
            return;
        }

        const routes = new Map();
        for (const train of state.trains) {
            const source = train.source.trim();
            const destination = train.destination.trim();
            const key = JSON.stringify([source.toLowerCase(), destination.toLowerCase()]);
            const route = routes.get(key) ?? { source, destination, count: 0, duration: Infinity };
            route.count += 1;
            route.duration = Math.min(route.duration, train.durationMinutes ?? Infinity);
            routes.set(key, route);
        }

        const shortcuts = [...routes.values()].sort((a, b) => b.count - a.count
            || a.source.localeCompare(b.source) || a.destination.localeCompare(b.destination)).slice(0, 4);
        container.innerHTML = shortcuts.map(({ source, destination, count, duration }) => {
            const durationLabel = formatJourneyDuration(duration);
            const trainCount = `${count} ${count === 1 ? "train" : "trains"}`;
            const detail = durationLabel ? `From ${durationLabel} · ${trainCount}` : trainCount;
            return `
                <button type="button" class="home-catalog-card route-chip" data-source="${escapeHtml(source)}" data-dest="${escapeHtml(destination)}">
                    ${renderHomeCatalogCardContent(`${source} → ${destination}`, detail)}
                </button>
            `;
        }).join("");

        container.querySelectorAll(".route-chip").forEach((chip) => {
            chip.addEventListener("click", () => {
                const source = chip.getAttribute("data-source");
                const dest = chip.getAttribute("data-dest");
                document.getElementById("heroSource").value = source;
                document.getElementById("heroDestination").value = dest;
                showRouteFromHome(source, dest, document.getElementById("heroDate").value);
            });
        });
    }

    function renderPopularTrainCards() {
        const container = document.getElementById("popularTrainCards");
        if (!container) return;

        if (!state.trains.length) {
            container.innerHTML = `<p class="catalog-message">No trains available</p>`;
            return;
        }

        const featuredNumbers = [12001, 12002, 12003, 12005];
        const featured = featuredNumbers.map((number) => state.trains.find((train) => train.trainNumber === number)).filter(Boolean);
        const others = state.trains.filter((train) => !featuredNumbers.includes(train.trainNumber));
        const popular = [...featured, ...others].slice(0, 4);

        container.innerHTML = popular.map((train) => `
            <button type="button" class="home-catalog-card popular-train-card" data-train-number="${escapeHtml(train.trainNumber)}">
                ${renderHomeCatalogCardContent(train.trainName, `${train.source} → ${train.destination}`)}
            </button>
        `).join("");

        container.querySelectorAll("[data-train-number]").forEach((card) => {
            card.addEventListener("click", () => openTrainDetails(Number(card.dataset.trainNumber)));
        });
    }

    function renderHomeCatalogCardContent(title, detail) {
        return `
            <span class="home-catalog-icon" aria-hidden="true"></span>
            <span class="home-catalog-copy"><strong>${escapeHtml(title)}</strong><span>${escapeHtml(detail)}</span></span>
            <span class="home-catalog-arrow" aria-hidden="true">›</span>
        `;
    }

    function showRouteFromHome(source, destination, journeyDate) {
        state.selectedJourneyDate = journeyDate;
        document.getElementById("bookJourneyDate").value = journeyDate;
        document.getElementById("trainsSourceInput").value = source;
        document.getElementById("trainsDestInput").value = destination;
        navigateTo("trains", true, { source, destination, journeyDate });
    }

    // =======================================================
    // B. Trains & Search Trains
    // =======================================================
    function bindTrainsEvents() {
        document.getElementById("showAllTrainsBtn").addEventListener("click", () => {
            resetTrainFilters();
            loadTrainResults(null);
        });

        document.getElementById("trainsRouteSearchForm").addEventListener("submit", (e) => {
            e.preventDefault();
            const source = document.getElementById("trainsSourceInput").value.trim();
            const destination = document.getElementById("trainsDestInput").value.trim();
            loadTrainResults({ source, destination, journeyDate: state.trainListQuery?.journeyDate });
        });

        document.getElementById("trainNumberSearchForm").addEventListener("submit", (e) => {
            e.preventDefault();
            const trainNumber = document.getElementById("trainNumberInput").value.trim();
            loadTrainResults({ trainNumber });
        });

        document.getElementById("maxTrainFareInput").addEventListener("input", renderTrains);
        document.getElementById("departureFilter").addEventListener("change", renderTrains);
        document.getElementById("trainSort").addEventListener("change", renderTrains);
        document.getElementById("resetTrainFiltersBtn").addEventListener("click", () => {
            resetTrainFilters();
            renderTrains();
        });

        const viewButtons = { cards: document.getElementById("viewCardsBtn"), table: document.getElementById("viewTableBtn") };
        Object.entries(viewButtons).forEach(([mode, button]) => {
            button.addEventListener("click", () => {
                state.trainsViewMode = mode;
                Object.values(viewButtons).forEach((viewButton) => {
                    const active = viewButton === button;
                    viewButton.classList.toggle("active", active);
                    viewButton.setAttribute("aria-pressed", String(active));
                });
                renderTrains();
            });
        });
    }

    function resetTrainFilters() {
        document.getElementById("maxTrainFareInput").value = "";
        document.getElementById("departureFilter").value = "";
    }

    async function loadTrainResults(query) {
        const request = ++state.trainListRequest;
        if (query !== state.trainListQuery) resetTrainFilters();
        state.trainListQuery = query;
        state.trainListLoading = true;
        state.trainListError = "";
        state.displayedTrains = [];

        const heading = document.getElementById("trainsHeading");
        const subtitle = document.getElementById("trainsSubtitle");
        let path = "/trains";
        heading.textContent = "Available trains";
        subtitle.hidden = !query?.journeyDate;
        if (query?.journeyDate) {
            subtitle.textContent = new Intl.DateTimeFormat("en-IN", { dateStyle: "full", timeZone: "UTC" })
                .format(new Date(query.journeyDate));
        }
        if (query?.trainNumber) {
            heading.textContent = `Train #${query.trainNumber}`;
            path = `/trains/${encodeURIComponent(query.trainNumber)}`;
        } else if (query) {
            const { source, destination } = query;
            heading.textContent = `${source} → ${destination}`;
            path = `/trains/search?${new URLSearchParams({ source, destination })}`;
        }
        renderTrains();

        try {
            const result = await apiRequest(path);
            if (request !== state.trainListRequest) return;
            state.displayedTrains = query?.trainNumber ? [result] : result;
            if (!query) state.trains = result;
            if (query && !query.trainNumber && result.length) {
                const source = searchTerminalLabel(result[0], "source", query.source);
                const destination = searchTerminalLabel(result[0], "destination", query.destination);
                heading.textContent = `${source} → ${destination}`;
            }
        } catch (err) {
            if (request !== state.trainListRequest) return;
            state.trainListError = err.message;
        }
        state.trainListLoading = false;
        renderTrains();
    }

    function renderTrains() {
        const container = document.getElementById("trainsContainer");
        const countEl = document.getElementById("trainsResultCount");
        if (state.trainListLoading) {
            countEl.textContent = "Loading trains…";
            container.replaceChildren();
            renderSeatAvailability([], "Loading…");
            return;
        }

        const maxFare = document.getElementById("maxTrainFareInput").valueAsNumber;
        const departureWindow = document.getElementById("departureFilter").value;
        const sortBy = document.getElementById("trainSort").value;
        const byDeparture = (a, b) => (a.departureTime ?? "99:99").localeCompare(b.departureTime ?? "99:99");
        const list = state.displayedTrains.filter((train) => {
            const hour = Number(train.departureTime?.slice(0, 2));
            const startHour = Number(departureWindow);
            return (Number.isNaN(maxFare) || train.farePerSeat <= maxFare)
                && (!departureWindow || (hour >= startHour && hour < startHour + 6));
        });
        list.sort((a, b) => {
            if (sortBy === "fare") return a.farePerSeat - b.farePerSeat || byDeparture(a, b);
            if (sortBy === "duration") {
                return (a.durationMinutes ?? 1440) - (b.durationMinutes ?? 1440) || byDeparture(a, b);
            }
            return byDeparture(a, b);
        });

        countEl.textContent = state.trainListError ? "Search unavailable" :
            `${list.length} train${list.length === 1 ? "" : "s"} found`;
        renderSeatAvailability(list, state.trainListError ? "Unavailable" : "No seats to show");

        if (!list.length) {
            const filtered = state.displayedTrains.length > 0;
            const title = state.trainListError ? "Train results unavailable" : "No matching trains";
            const message = state.trainListError || (filtered ? "Try a different fare or departure time." :
                "Try a different route or view the full timetable.");
            container.innerHTML = `
                <div class="card empty-state">
                    <h3>${title}</h3>
                    <p>${escapeHtml(message)}</p>
                    <button type="button" class="btn btn-primary" id="emptyResetTrainsBtn">${filtered ? "Reset filters" : "Show all trains"}</button>
                </div>
            `;
            document.getElementById("emptyResetTrainsBtn").addEventListener("click", () => {
                if (filtered) {
                    resetTrainFilters();
                    renderTrains();
                } else {
                    loadTrainResults(null);
                }
            });
            return;
        }

        if (state.trainsViewMode === "table") {
            container.innerHTML = `
                <div class="table-wrapper">
                    <table class="data-table">
                        <thead>
                            <tr>
                                <th>Train No.</th>
                                <th>Train Name</th>
                                <th>Departure</th>
                                <th>Arrival</th>
                                <th>Seats (Avail / Total)</th>
                                <th>Fare / Seat</th>
                                <th>Actions</th>
                            </tr>
                        </thead>
                        <tbody>
                            ${list.map((t) => {
                                const badge = getSeatBadge(t);
                                return `
                                    <tr>
                                        <td><strong>#${t.trainNumber}</strong></td>
                                        <td>${escapeHtml(t.trainName)}</td>
                                        <td>${escapeHtml(stationLabel(t, "source"))}<br>${renderScheduleTime(t.departureTime)}</td>
                                        <td>${escapeHtml(stationLabel(t, "destination"))}<br>${renderScheduleTime(t.arrivalTime, arrivesNextDay(t))}</td>
                                        <td>
                                            <strong>${t.availableSeats}</strong> / ${t.totalSeats}
                                            <span class="badge ${badge.cls}" style="margin-left:6px;">${badge.label}</span>
                                        </td>
                                        <td><strong>${formatCurrency(t.farePerSeat)}</strong></td>
                                        <td>
                                            <div class="table-actions">
                                                <button type="button" class="btn btn-outline btn-sm" data-view-train="${t.trainNumber}">View Details</button>
                                                <button type="button" class="btn btn-primary btn-sm" data-book-train="${t.trainNumber}">${bookingActionLabel(t)}</button>
                                            </div>
                                        </td>
                                    </tr>
                                `;
                            }).join("")}
                        </tbody>
                    </table>
                </div>
            `;
        } else {
            container.innerHTML = list.map((t) => {
                const badge = getSeatBadge(t);
                return `
                    <article class="train-card">
                        <div class="train-card-top">
                            <div class="train-card-heading">
                                <h3>${escapeHtml(t.trainName)}</h3>
                                <span class="train-card-number">#${t.trainNumber}</span>
                            </div>
                            <span class="badge ${badge.cls}">${badge.label}</span>
                        </div>

                        ${renderTrainSchedule(t)}

                        <div class="train-card-footer">
                            <div class="train-card-availability">
                                <span>${t.availableSeats} / ${t.totalSeats} seats available${waitlistCountLabel(t)}</span>
                                <button type="button" class="train-details-link" data-view-train="${t.trainNumber}">View details</button>
                            </div>
                            <div class="train-card-booking">
                                <p class="fare-tag"><strong>${formatCurrency(t.farePerSeat)}</strong> <span>/ seat</span></p>
                                <button type="button" class="btn btn-primary btn-sm" data-book-train="${t.trainNumber}">
                                    ${bookingActionLabel(t)}
                                </button>
                            </div>
                        </div>
                    </article>
                `;
            }).join("");
        }

        container.querySelectorAll("[data-view-train]").forEach((btn) => {
            btn.addEventListener("click", () => openTrainDetails(Number(btn.getAttribute("data-view-train"))));
        });

        container.querySelectorAll("[data-book-train]").forEach((btn) => {
            btn.addEventListener("click", () => startBookingForTrain(Number(btn.getAttribute("data-book-train"))));
        });
    }

    function renderSeatAvailability(trains, emptyLabel) {
        let total = 0;
        let available = 0;
        for (const train of trains) {
            total += train.totalSeats;
            available += train.availableSeats;
        }

        const hasSeats = total > 0;
        const availableShare = hasSeats ? available / total : 0;
        const chart = document.getElementById("seatAvailabilityChart");
        chart.classList.toggle("has-seats", hasSeats);
        chart.style.setProperty("--available-share", `${availableShare * 100}%`);
        document.getElementById("seatAvailabilityPercent").textContent = hasSeats ? seatPercentFormat.format(availableShare) : "—";
        document.getElementById("seatAvailabilityLabel").textContent = hasSeats ? "Seats available" : emptyLabel;
        document.getElementById("seatAvailabilityAvailable").textContent = hasSeats ? seatCountFormat.format(available) : "—";
        document.getElementById("seatAvailabilityBooked").textContent = hasSeats ? seatCountFormat.format(total - available) : "—";
    }

    function renderTrainSchedule(train) {
        const label = formatJourneyDuration(train.durationMinutes);
        return `
            <div class="train-schedule">
                <div class="schedule-station">
                    ${renderScheduleTime(train.departureTime)}
                    <span>${escapeHtml(stationLabel(train, "source"))}</span>
                </div>
                <div class="schedule-line">${label ? `<span>${label}</span>` : ""}</div>
                <div class="schedule-station schedule-arrival">
                    ${renderScheduleTime(train.arrivalTime, arrivesNextDay(train))}
                    <span>${escapeHtml(stationLabel(train, "destination"))}</span>
                </div>
            </div>
        `;
    }

    function formatJourneyDuration(minutes) {
        if (!Number.isFinite(minutes)) return "";
        return `${Math.floor(minutes / 60)}h ${minutes % 60}m`;
    }

    function arrivesNextDay(train) {
        return train.departureTime && train.arrivalTime && train.arrivalTime < train.departureTime;
    }

    function renderScheduleTime(time, nextDay) {
        const day = nextDay ? `<small title="Arrives the next day">+1 day</small>` : "";
        return time ? `<time datetime="${escapeHtml(time)}">${escapeHtml(time)}</time>${day}` : "&mdash;";
    }

    function getSeatBadge(train) {
        if (train.availableSeats === 0) return { cls: "badge-full", label: "Full" };
        if (!getBookableSeats(train)) return { cls: "badge-limited", label: "Waitlist open" };
        if (train.availableSeats <= Math.max(10, Math.floor(train.totalSeats * 0.2))) {
            return { cls: "badge-limited", label: "Filling Fast" };
        }
        return { cls: "badge-available", label: "Available" };
    }

    function getBookableSeats(train) {
        return train.bookableSeats ?? train.availableSeats;
    }

    function bookingActionLabel(train, passengerCount = 1) {
        return getBookableSeats(train) < passengerCount ? "Join waitlist" : "Book ticket";
    }

    function waitlistCountLabel(train) {
        const count = train.waitlistedBookings;
        return count > 0 ? ` · ${count} ${count === 1 ? "booking" : "bookings"} in queue` : "";
    }

    // =======================================================
    // C. Train Details
    // =======================================================
    function bindTrainDetailsEvents() {
        document.getElementById("detailLookupForm").addEventListener("submit", async (e) => {
            e.preventDefault();
            const num = document.getElementById("detailLookupInput").value.trim();
            if (num) {
                await openTrainDetails(Number(num));
            }
        });
    }

    async function openTrainDetails(trainNumber) {
        navigateTo("train-details");
        const container = document.getElementById("trainDetailsContainer");
        container.innerHTML = `<div class="card empty-state"><p>Loading train details…</p></div>`;

        try {
            const [train, availability] = await Promise.all([
                apiRequest(`/trains/${encodeURIComponent(trainNumber)}`),
                apiRequest(`/trains/${encodeURIComponent(trainNumber)}/availability`)
            ]);
            state.selectedTrainForDetails = train;
            document.getElementById("detailLookupInput").value = String(train.trainNumber);

            const badge = getSeatBadge(train);
            const pct = availability.totalSeats > 0
                ? Math.round((availability.availableSeats / availability.totalSeats) * 100)
                : 0;

            container.innerHTML = `
                <div class="card details-hero-card">
                    <div class="details-top">
                        <div>
                            <span class="train-num-badge">Train #${train.trainNumber}</span>
                            <h2 style="font-size:1.65rem; color:var(--navy-900); margin-top:4px;">${escapeHtml(train.trainName)}</h2>
                        </div>
                        <div style="text-align:right;">
                            <span class="badge ${badge.cls}" style="font-size:0.85rem; padding:6px 14px;">${badge.label}</span>
                            <div style="margin-top:8px; font-size:1.35rem; font-weight:800; color:var(--blue-700);">
                                ${formatCurrency(train.farePerSeat)} <span style="font-size:0.82rem; font-weight:500; color:var(--slate-500);">/ seat</span>
                            </div>
                        </div>
                    </div>

                    ${renderTrainSchedule(train)}

                    <div class="details-grid">
                        <div class="detail-stat-box">
                            <span>Total Capacity</span>
                            <strong>${availability.totalSeats} Seats</strong>
                        </div>
                        <div class="detail-stat-box">
                            <span>Remaining Seats</span>
                            <strong style="color:var(--green-700);">${availability.availableSeats} Seats</strong>
                        </div>
                        <div class="detail-stat-box">
                            <span>Booked Seats</span>
                            <strong>${availability.bookedSeats} Seats</strong>
                        </div>
                        <div class="detail-stat-box">
                            <span>Fare Per Seat</span>
                            <strong>${formatCurrency(train.farePerSeat)}</strong>
                        </div>
                    </div>

                    <div class="seat-progress-block" style="margin-bottom:24px;">
                        <div class="seat-meta">
                            <span>Remaining seats${waitlistCountLabel(train)}</span>
                            <strong>${pct}% Available</strong>
                        </div>
                        <div class="progress-track" style="height:10px;">
                            <div class="progress-fill ${train.availableSeats === 0 ? "full" : pct <= 25 ? "low" : ""}" style="width:${pct}%"></div>
                        </div>
                    </div>

                    <div class="header-actions">
                        <button type="button" class="btn btn-primary btn-lg" id="detailBookNowBtn">
                            ${bookingActionLabel(train)}
                        </button>
                        <button type="button" class="btn btn-outline btn-lg" id="detailRefreshBtn">Refresh Availability</button>
                    </div>
                </div>
            `;

            document.getElementById("detailBookNowBtn").addEventListener("click", () => startBookingForTrain(train.trainNumber));
            document.getElementById("detailRefreshBtn").addEventListener("click", () => openTrainDetails(train.trainNumber));
        } catch (err) {
            container.innerHTML = `
                <div class="card empty-state">
                    <h3>Train Not Found</h3>
                    <p>${escapeHtml(err.message)}</p>
                    <button type="button" class="btn btn-primary" data-nav="trains">Browse All Trains</button>
                </div>
            `;
            container.querySelector("[data-nav='trains']").addEventListener("click", () => navigateTo("trains"));
        }
    }

    // =======================================================
    // D. Book Tickets
    // =======================================================
    function bindBookingEvents() {
        const trainSelect = document.getElementById("bookTrainSelect");
        const addPassengerBtn = document.getElementById("addPassengerBtn");
        const bookingForm = document.getElementById("bookingForm");
        const bookDate = document.getElementById("bookJourneyDate");

        trainSelect.addEventListener("change", () => {
            updateSelectedTrainBanner();
            updateFarePreview();
        });

        bookDate.addEventListener("change", () => {
            state.selectedJourneyDate = bookDate.value;
        });

        addPassengerBtn.addEventListener("click", () => {
            state.passengers.push(createEmptyPassenger());
            renderPassengerRows();
            updateSelectedTrainBanner();
            updateFarePreview();
        });

        bookingForm.addEventListener("submit", handleBookingSubmit);
    }

    function startBookingForTrain(trainNumber) {
        if (!requireAccount(() => startBookingForTrain(trainNumber), "Sign in to continue with this train.")) return;
        const revision = state.accountRevision;
        navigateTo("book");
        const confirmationPanel = document.getElementById("bookingConfirmationPanel");
        const workspace = document.getElementById("bookingWorkspace");
        confirmationPanel.classList.add("hidden");
        workspace.classList.remove("hidden");

        refreshTrains().then(() => {
            if (revision !== state.accountRevision) return;
            populateTrainSelect(trainNumber);
            updateSelectedTrainBanner();
            updateFarePreview();
        });
    }

    function populateTrainSelect(preferredTrainNumber) {
        const select = document.getElementById("bookTrainSelect");
        const currentValue = preferredTrainNumber ? String(preferredTrainNumber) : select.value;

        select.innerHTML = `<option value="">-- Select a Train --</option>` +
            state.trains.map((t) => `
                <option value="${t.trainNumber}">
                    #${t.trainNumber} — ${escapeHtml(t.trainName)} (${escapeHtml(trainRouteLabel(t))}) [${getBookableSeats(t) ? `${getBookableSeats(t)} seats left` : "Waitlist"}]
                </option>
            `).join("");

        if (currentValue && state.trains.some((t) => String(t.trainNumber) === currentValue)) {
            select.value = currentValue;
        }
        updateSelectedTrainBanner();
    }

    function getSelectedBookingTrain() {
        const select = document.getElementById("bookTrainSelect");
        return state.trains.find((train) => String(train.trainNumber) === select.value);
    }

    function updateSelectedTrainBanner() {
        const banner = document.getElementById("selectedTrainBanner");
        const train = getSelectedBookingTrain();
        const count = state.passengers.length;
        const waitlisted = train && count <= train.totalSeats && count > getBookableSeats(train);
        const notice = document.getElementById("bookingWaitlistNotice");
        notice.classList.toggle("hidden", !waitlisted);
        notice.textContent = waitlisted
            ? "Your group will join the queue if seats are still unavailable when you submit. The fare is recorded only once the whole group is confirmed."
            : "";
        document.getElementById("summaryFareLabel").textContent = waitlisted ? "Fare if confirmed" : "Total fare";
        const submit = document.getElementById("confirmBookingBtn");
        if (!submit.disabled) submit.textContent = waitlisted ? "Join waitlist" : "Confirm & Book Ticket";

        if (!train) {
            banner.classList.add("hidden");
            banner.innerHTML = "";
            document.getElementById("summaryTrainName").textContent = "None selected";
            document.getElementById("summaryRoute").textContent = "—";
            document.getElementById("summarySeats").textContent = "—";
            return;
        }

        banner.classList.remove("hidden");
        banner.innerHTML = `
            <div>
                <strong>#${train.trainNumber} ${escapeHtml(train.trainName)}</strong>
                <div>${escapeHtml(trainRouteLabel(train))}</div>
                ${train.departureTime && train.arrivalTime ?
                    `<div>${renderScheduleTime(train.departureTime)} &rarr; ${renderScheduleTime(train.arrivalTime, arrivesNextDay(train))}</div>` : ""}
                ${count > train.totalSeats ? `<div class="field-error">This train can seat at most ${train.totalSeats} passengers in one booking.</div>` : ""}
            </div>
            <div>
                <span class="badge ${getSeatBadge(train).cls}">${train.availableSeats} / ${train.totalSeats} seats available${waitlistCountLabel(train)}</span>
            </div>
        `;

        document.getElementById("summaryTrainName").textContent = `#${train.trainNumber} ${train.trainName}`;
        document.getElementById("summaryRoute").textContent = trainRouteLabel(train);
        document.getElementById("summarySeats").textContent = `${getBookableSeats(train)} / ${train.totalSeats}`;
    }

    function renderPassengerRows() {
        const listEl = document.getElementById("passengersList");
        listEl.innerHTML = state.passengers.map((p, idx) => `
            <div class="passenger-item" data-p-index="${idx}">
                <div class="passenger-item-head">
                    <strong>Passenger ${idx + 1}</strong>
                    ${state.passengers.length > 1
                        ? `<button type="button" class="btn-remove-passenger" data-remove-p="${idx}">Remove</button>`
                        : ""}
                </div>
                <div class="passenger-fields-grid">
                    <div class="form-group">
                        <label for="p-name-${idx}">Full Name <span class="req">*</span></label>
                        <input type="text" id="p-name-${idx}" data-field="name" data-idx="${idx}" value="${escapeHtml(p.name)}" placeholder="e.g. Aarav Sharma" required>
                        <span class="field-error" id="err-name-${idx}"></span>
                    </div>
                    <div class="form-group">
                        <label for="p-age-${idx}">Age <span class="req">*</span></label>
                        <input type="number" id="p-age-${idx}" data-field="age" data-idx="${idx}" value="${escapeHtml(p.age)}" min="1" placeholder="Age" required>
                        <span class="field-error" id="err-age-${idx}"></span>
                    </div>
                    <div class="form-group">
                        <label for="p-gender-${idx}">Gender <span class="req">*</span></label>
                        <select id="p-gender-${idx}" data-field="gender" data-idx="${idx}">
                            <option value="Male" ${p.gender === "Male" ? "selected" : ""}>Male</option>
                            <option value="Female" ${p.gender === "Female" ? "selected" : ""}>Female</option>
                            <option value="Other" ${p.gender === "Other" ? "selected" : ""}>Other</option>
                        </select>
                        <span class="field-error" id="err-gender-${idx}"></span>
                    </div>
                    <div class="form-group">
                        <label for="p-phone-${idx}">10-Digit Phone <span class="req">*</span></label>
                        <input type="tel" id="p-phone-${idx}" data-field="phoneNumber" data-idx="${idx}" value="${escapeHtml(p.phoneNumber)}" maxlength="10" inputmode="numeric" placeholder="9876543210" required>
                        <span class="field-error" id="err-phone-${idx}"></span>
                    </div>
                </div>
            </div>
        `).join("");

        listEl.querySelectorAll("[data-field]").forEach((input) => {
            const eventType = input.tagName === "SELECT" ? "change" : "input";
            input.addEventListener(eventType, (e) => {
                const idx = Number(e.target.getAttribute("data-idx"));
                const field = e.target.getAttribute("data-field");
                state.passengers[idx][field] = e.target.value;
                validateSingleField(idx, field);
            });
        });

        listEl.querySelectorAll("[data-remove-p]").forEach((btn) => {
            btn.addEventListener("click", () => {
                const idx = Number(btn.getAttribute("data-remove-p"));
                state.passengers.splice(idx, 1);
                renderPassengerRows();
                updateSelectedTrainBanner();
                updateFarePreview();
            });
        });

        document.getElementById("summaryPassengerCount").textContent = String(state.passengers.length);
    }

    function validateSingleField(idx, field) {
        const p = state.passengers[idx];
        if (field === "name") {
            const valid = p.name && p.name.trim().length > 0;
            setFieldError(`p-name-${idx}`, `err-name-${idx}`, valid ? "" : "Name is required.");
            return valid;
        }
        if (field === "age") {
            const ageNum = Number(p.age);
            const valid = Number.isInteger(ageNum) && ageNum >= 1;
            setFieldError(`p-age-${idx}`, `err-age-${idx}`, valid ? "" : "Age must be at least 1.");
            return valid;
        }
        if (field === "gender") {
            const valid = ["Male", "Female", "Other"].includes(p.gender);
            setFieldError(`p-gender-${idx}`, `err-gender-${idx}`, valid ? "" : "Select Male, Female or Other.");
            return valid;
        }
        if (field === "phoneNumber") {
            const valid = /^\d{10}$/.test((p.phoneNumber || "").trim());
            setFieldError(`p-phone-${idx}`, `err-phone-${idx}`, valid ? "" : "Enter exactly 10 digits.");
            return valid;
        }
        return true;
    }

    function setFieldError(inputId, errorId, message) {
        const input = document.getElementById(inputId);
        const err = document.getElementById(errorId);
        if (input) input.classList.toggle("input-error", Boolean(message));
        if (err) err.textContent = message;
    }

    async function updateFarePreview() {
        const trainNumber = document.getElementById("bookTrainSelect").value;
        const count = state.passengers.length;
        document.getElementById("summaryPassengerCount").textContent = String(count);

        if (!trainNumber) {
            document.getElementById("summaryFarePerSeat").textContent = "Rs. 0.00";
            document.getElementById("summaryTotalFare").textContent = "Rs. 0.00";
            return;
        }

        try {
            const params = new URLSearchParams({ trainNumber, passengers: String(count) });
            const fareData = await apiRequest(`/fare?${params.toString()}`);
            document.getElementById("summaryFarePerSeat").textContent = formatCurrency(fareData.farePerSeat);
            document.getElementById("summaryTotalFare").textContent = formatCurrency(fareData.totalFare);
        } catch (err) {
            document.getElementById("summaryTotalFare").textContent = "—";
        }
    }

    async function handleBookingSubmit(e) {
        e.preventDefault();
        if (!requireAccount(() => navigateTo("book"))) return;
        const revision = state.accountRevision;
        const btn = document.getElementById("confirmBookingBtn");
        if (btn.disabled) return;
        const errorBanner = document.getElementById("bookingFormError");
        errorBanner.classList.add("hidden");

        const train = getSelectedBookingTrain();
        if (!train) {
            showBookingError("Please select a train before confirming your booking.");
            return;
        }
        const count = state.passengers.length;
        if (count > train.totalSeats) {
            showBookingError(`This train can seat at most ${train.totalSeats} passengers in one booking.`);
            return;
        }

        let allValid = true;
        state.passengers.forEach((_, idx) => {
            if (!validateSingleField(idx, "name")) allValid = false;
            if (!validateSingleField(idx, "age")) allValid = false;
            if (!validateSingleField(idx, "gender")) allValid = false;
            if (!validateSingleField(idx, "phoneNumber")) allValid = false;
        });

        if (!allValid) {
            showBookingError("Please correct the highlighted passenger details before submitting.");
            return;
        }

        const allowWaitlist = count > getBookableSeats(train);
        const journeyDate = document.getElementById("bookJourneyDate").value || state.selectedJourneyDate;
        btn.disabled = true;
        btn.textContent = allowWaitlist ? "Joining waitlist…" : "Booking…";

        try {
            const payload = {
                trainNumber: train.trainNumber,
                allowWaitlist,
                passengers: state.passengers.map((p) => ({
                    name: p.name.trim(),
                    age: Number(p.age),
                    gender: p.gender,
                    phoneNumber: p.phoneNumber.trim()
                }))
            };

            const booking = await apiRequest("/bookings", {
                method: "POST",
                body: JSON.stringify(payload)
            });

            const outcome = isWaitlisted(booking) ? "Added to waitlist" : "Booking confirmed";
            showToast(`${outcome}. PNR ${booking.pnrNumber}`, "success");
            await refreshTrains();
            if (revision === state.accountRevision) renderBookingConfirmation(booking, journeyDate);
        } catch (err) {
            if (err.name === "AbortError" || revision !== state.accountRevision) return;
            showBookingError(err.message);
            await refreshTrains();
        } finally {
            if (revision === state.accountRevision) {
                btn.disabled = false;
                updateSelectedTrainBanner();
            }
        }
    }

    function showBookingError(message) {
        const errorBanner = document.getElementById("bookingFormError");
        errorBanner.textContent = message;
        errorBanner.classList.remove("hidden");
    }

    function renderBookingConfirmation(booking, journeyDate) {
        const workspace = document.getElementById("bookingWorkspace");
        const panel = document.getElementById("bookingConfirmationPanel");
        const waitlisted = isWaitlisted(booking);

        workspace.classList.add("hidden");
        panel.classList.remove("hidden");
        panel.innerHTML = `
            <div class="card confirmation-card${waitlisted ? " waitlist-confirmation" : ""}">
                <div class="confirmation-header">
                    <div>
                        <h2 style="color:var(--navy-900);">${waitlisted ? "Added to waitlist" : "Booking confirmed"}</h2>
                        ${waitlisted ? renderBookingStatusBadge(booking) : ""}
                    </div>
                    <div class="pnr-highlight-box">
                        <div>
                            <span>PNR Number</span>
                            <strong>${booking.pnrNumber}</strong>
                        </div>
                        <button type="button" class="btn btn-sm btn-primary" id="copyPnrBtn">Copy PNR</button>
                    </div>
                </div>

                ${renderBookingDetailBody(booking, journeyDate)}

                <div class="header-actions" style="margin-top:22px;">
                    <button type="button" class="btn btn-primary" id="bookAnotherBtn">Book Another Ticket</button>
                    <button type="button" class="btn btn-secondary" id="viewCreatedPnrBtn">View in PNR Status</button>
                    <button type="button" class="btn btn-outline" id="goMyBookingsBtn">Go to My Bookings</button>
                </div>
            </div>
        `;

        document.getElementById("copyPnrBtn").addEventListener("click", () => {
            navigator.clipboard?.writeText(String(booking.pnrNumber));
            showToast(`PNR ${booking.pnrNumber} copied to clipboard.`, "success");
        });

        document.getElementById("bookAnotherBtn").addEventListener("click", () => {
            state.passengers = [createEmptyPassenger()];
            renderPassengerRows();
            panel.classList.add("hidden");
            workspace.classList.remove("hidden");
            populateTrainSelect();
            updateFarePreview();
        });

        document.getElementById("viewCreatedPnrBtn").addEventListener("click", () => {
            document.getElementById("pnrInput").value = String(booking.pnrNumber);
            navigateTo("pnr");
            lookupPnrStatus(String(booking.pnrNumber));
        });

        document.getElementById("goMyBookingsBtn").addEventListener("click", () => navigateTo("bookings"));
    }

    // =======================================================
    // F. PNR Status
    // =======================================================
    function bindPnrEvents() {
        document.getElementById("pnrSearchForm").addEventListener("submit", async (e) => {
            e.preventDefault();
            const pnr = document.getElementById("pnrInput").value.trim();
            await lookupPnrStatus(pnr);
        });
    }

    async function lookupPnrStatus(pnr) {
        const container = document.getElementById("pnrResultContainer");
        container.innerHTML = `<div class="card empty-state"><p>Looking up PNR ${escapeHtml(pnr)}…</p></div>`;

        try {
            const booking = await apiRequest(`/bookings/${encodeURIComponent(pnr)}`);

            container.innerHTML = `
                <div class="card details-hero-card">
                    <div class="details-top">
                        <div>
                            <h2 style="color:var(--navy-900);">PNR #${booking.pnrNumber}</h2>
                        </div>
                        ${renderBookingStatusBadge(booking)}
                    </div>

                    ${renderBookingDetailBody(booking)}

                    ${canCancelBooking(booking) ? `
                        <div class="header-actions" style="margin-top:20px;">
                            <button type="button" class="btn btn-danger" id="pnrToCancelBtn">${isWaitlisted(booking) ? "Leave waitlist" : "Cancel ticket"}</button>
                        </div>
                    ` : ""}
                </div>
            `;

            const cancelBtn = document.getElementById("pnrToCancelBtn");
            if (cancelBtn) {
                cancelBtn.addEventListener("click", () => {
                    document.getElementById("cancelPnrInput").value = String(booking.pnrNumber);
                    navigateTo("cancel");
                    lookupCancelBooking(String(booking.pnrNumber));
                });
            }
        } catch (err) {
            if (err.name === "AbortError") return;
            container.innerHTML = `
                <div class="alert alert-error">${escapeHtml(err.message)}</div>
            `;
        }
    }

    // =======================================================
    // E. Cancel Ticket
    // =======================================================
    function bindCancelEvents() {
        document.getElementById("cancelLookupForm").addEventListener("submit", async (e) => {
            e.preventDefault();
            const pnr = document.getElementById("cancelPnrInput").value.trim();
            await lookupCancelBooking(pnr);
        });

        document.getElementById("closeCancelModalBtn").addEventListener("click", closeCancelModal);
        document.getElementById("abortCancelModalBtn").addEventListener("click", closeCancelModal);
        document.getElementById("confirmCancelModalBtn").addEventListener("click", executeTicketCancellation);
    }

    async function lookupCancelBooking(pnr) {
        const container = document.getElementById("cancelResultContainer");
        container.innerHTML = `<div class="card empty-state"><p>Loading booking #${escapeHtml(pnr)}…</p></div>`;

        try {
            const booking = await apiRequest(`/bookings/${encodeURIComponent(pnr)}`);
            state.currentCancelBooking = booking;
            renderCancelBookingCard(booking);
        } catch (err) {
            if (err.name === "AbortError") return;
            state.currentCancelBooking = null;
            container.innerHTML = `<div class="alert alert-error">${escapeHtml(err.message)}</div>`;
        }
    }

    function renderCancelBookingCard(booking, statusBannerHtml = "") {
        const container = document.getElementById("cancelResultContainer");

        container.innerHTML = `
            ${statusBannerHtml}
            <div class="card details-hero-card">
                <div class="details-top">
                    <div>
                        <h2 style="color:var(--navy-900);">PNR #${booking.pnrNumber}</h2>
                    </div>
                    ${renderBookingStatusBadge(booking)}
                </div>

                ${renderBookingDetailBody(booking)}

                <div class="header-actions" style="margin-top:22px;">
                    ${canCancelBooking(booking)
                        ? `<button type="button" class="btn btn-danger btn-lg" id="openCancelModalBtn">${isWaitlisted(booking) ? "Leave waitlist" : "Cancel ticket"}</button>`
                        : `<span class="alert alert-info" style="margin:0;">This booking has already been cancelled.</span>`
                    }
                </div>
            </div>
        `;

        const openBtn = document.getElementById("openCancelModalBtn");
        if (openBtn) {
            openBtn.addEventListener("click", () => openCancelModal(booking));
        }
    }

    function openCancelModal(booking) {
        state.pendingCancelPnr = booking.pnrNumber;
        document.getElementById("cancelModalMessage").innerHTML = `
            Are you sure you want to cancel <strong>PNR #${booking.pnrNumber}</strong> on
            <strong>${escapeHtml(booking.train.trainName)}</strong>?<br><br>
            ${isWaitlisted(booking)
                ? "This removes your group from the waitlist."
                : `This releases <strong>${booking.passengerCount} ${booking.passengerCount === 1 ? "seat" : "seats"}</strong> and may confirm groups on the waitlist.`}
        `;
        document.getElementById("cancelModal").classList.remove("hidden");
    }

    function closeCancelModal() {
        state.pendingCancelPnr = null;
        document.getElementById("cancelModal").classList.add("hidden");
    }

    async function executeTicketCancellation() {
        if (!state.pendingCancelPnr) return;
        const revision = state.accountRevision;
        const pnr = state.pendingCancelPnr;
        const confirmBtn = document.getElementById("confirmCancelModalBtn");
        confirmBtn.disabled = true;
        confirmBtn.textContent = "Cancelling...";

        try {
            const res = await apiRequest(`/bookings/${encodeURIComponent(pnr)}/cancel`, {
                method: "POST"
            });

            closeCancelModal();
            showToast(res.message, "success");
            await refreshTrains();
            if (revision !== state.accountRevision) return;
            populateTrainSelect();

            if (document.getElementById("section-cancel").classList.contains("active")) {
                renderCancelBookingCard(
                    res.booking,
                    `<div class="alert alert-success">${escapeHtml(res.message)}</div>`
                );
            }
            if (document.getElementById("section-bookings").classList.contains("active")) {
                await loadAllBookings();
            }
        } catch (err) {
            if (err.name === "AbortError" || revision !== state.accountRevision) return;
            closeCancelModal();
            showToast(err.message, "error");
        } finally {
            if (revision === state.accountRevision) {
                confirmBtn.disabled = false;
                confirmBtn.textContent = "Confirm cancellation";
            }
        }
    }

    // =======================================================
    // G. My Bookings
    // =======================================================
    function bindBookingsEvents() {
        document.getElementById("refreshBookingsBtn").addEventListener("click", loadAllBookings);
        document.getElementById("claimBookingForm").addEventListener("submit", claimExistingBooking);
    }

    async function claimExistingBooking(event) {
        event.preventDefault();
        const button = document.getElementById("claimBookingBtn");
        if (button.disabled) return;
        const revision = state.accountRevision;
        const form = event.currentTarget;
        setAccountMessage("claimBookingError", "");
        button.disabled = true;
        try {
            await apiRequest("/bookings/claim", {
                method: "POST",
                body: JSON.stringify({
                    pnrNumber: document.getElementById("claimPnr").value.trim(),
                    phoneNumber: document.getElementById("claimPhone").value.trim()
                })
            });
            form.reset();
            document.getElementById("claimBookingPanel").open = false;
            showToast("Ticket added to your account.", "success");
            await loadAllBookings();
        } catch (err) {
            if (err.name !== "AbortError" && revision === state.accountRevision) {
                setAccountMessage("claimBookingError", err.message);
            }
        } finally {
            if (revision === state.accountRevision) button.disabled = false;
        }
    }

    // =======================================================
    // H. Contact Support Form (persisted via POST /api/contact)
    // =======================================================
    function bindContactEvents() {
        const form = document.getElementById("contactForm");
        if (!form) return;

        ["contactName", "contactEmail", "contactSubject", "contactMessage"].forEach((id) => {
            const el = document.getElementById(id);
            if (el) {
                el.addEventListener("input", () => validateContactField(id));
            }
        });

        form.addEventListener("submit", handleContactSubmit);
    }

    function validateContactField(fieldId) {
        const value = (document.getElementById(fieldId)?.value || "").trim();
        if (fieldId === "contactName") {
            const ok = value.length > 0;
            setFieldError("contactName", "err-contactName", ok ? "" : "Full name is required.");
            return ok;
        }
        if (fieldId === "contactEmail") {
            const ok = /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(value);
            setFieldError("contactEmail", "err-contactEmail", ok ? "" : "Enter a valid email address.");
            return ok;
        }
        if (fieldId === "contactSubject") {
            const ok = value.length > 0;
            setFieldError("contactSubject", "err-contactSubject", ok ? "" : "Subject is required.");
            return ok;
        }
        if (fieldId === "contactMessage") {
            const ok = value.length >= 10;
            setFieldError("contactMessage", "err-contactMessage", ok ? "" : "Message must be at least 10 characters.");
            return ok;
        }
        return true;
    }

    async function handleContactSubmit(e) {
        e.preventDefault();
        const statusEl = document.getElementById("contactFormStatus");
        statusEl.className = "alert hidden";

        const fields = ["contactName", "contactEmail", "contactSubject", "contactMessage"];
        const allValid = fields.every((id) => validateContactField(id));
        if (!allValid) {
            statusEl.className = "alert alert-error";
            statusEl.textContent = "Please fix the highlighted fields before sending your message.";
            return;
        }

        const btn = document.getElementById("contactSubmitBtn");
        btn.disabled = true;
        btn.textContent = "Sending...";

        try {
            const payload = {
                name: document.getElementById("contactName").value.trim(),
                email: document.getElementById("contactEmail").value.trim(),
                subject: document.getElementById("contactSubject").value.trim(),
                message: document.getElementById("contactMessage").value.trim()
            };

            const res = await apiRequest("/contact", {
                method: "POST",
                body: JSON.stringify(payload)
            });

            statusEl.className = "alert alert-success";
            statusEl.textContent = res.message;
            showToast(res.message, "success");
            document.getElementById("contactForm").reset();
        } catch (err) {
            statusEl.className = "alert alert-error";
            statusEl.textContent = err.message;
            showToast(err.message, "error");
        } finally {
            btn.disabled = false;
            btn.textContent = "Send Message";
        }
    }

    async function loadAllBookings() {
        if (!state.account) return;
        const container = document.getElementById("myBookingsContainer");
        container.innerHTML = `<div class="card empty-state"><p>Loading bookings…</p></div>`;

        try {
            const bookings = await apiRequest("/bookings");

            const confirmedCount = bookings.filter((b) => b.bookingStatus === "CONFIRMED").length;
            const waitlistedCount = bookings.filter(isWaitlisted).length;
            const cancelledCount = bookings.filter((b) => b.bookingStatus === "CANCELLED").length;
            document.getElementById("statTotalBookings").textContent = String(bookings.length);
            document.getElementById("statConfirmedBookings").textContent = String(confirmedCount);
            document.getElementById("statWaitlistedBookings").textContent = String(waitlistedCount);
            document.getElementById("statCancelledBookings").textContent = String(cancelledCount);

            if (!bookings.length) {
                container.innerHTML = `
                    <div class="card empty-state">
                        <h3>No bookings yet</h3>
                        <button type="button" class="btn btn-primary" id="emptyBookBtn">Book a ticket</button>
                    </div>
                `;
                document.getElementById("emptyBookBtn").addEventListener("click", () => navigateTo("book"));
                return;
            }

            container.innerHTML = `
                <div class="table-wrapper">
                    <table class="data-table">
                        <thead>
                            <tr>
                                <th>PNR Number</th>
                                <th>Train</th>
                                <th>Route</th>
                                <th>Passengers</th>
                                <th>Total Fare</th>
                                <th>Status</th>
                                <th>Actions</th>
                            </tr>
                        </thead>
                        <tbody>
                            ${bookings.map((b) => {
                                const names = b.passengers.map((p) => escapeHtml(p.name)).join(", ");
                                return `
                                    <tr>
                                        <td><strong>#${b.pnrNumber}</strong></td>
                                        <td>
                                            <strong>${escapeHtml(b.train.trainName)}</strong><br>
                                            <span class="muted-text">Train #${b.train.trainNumber}</span>
                                        </td>
                                        <td>${escapeHtml(trainRouteLabel(b.train))}</td>
                                        <td>
                                            <strong>${b.passengerCount}</strong> ${b.passengerCount === 1 ? "passenger" : "passengers"}
                                            ${names ? `<br><span class="muted-text">${names}</span>` : ""}
                                        </td>
                                        <td><strong>${formatCurrency(b.totalFare)}</strong></td>
                                        <td>${renderBookingStatusBadge(b)}</td>
                                        <td>
                                            <div class="table-actions">
                                                <button type="button" class="btn btn-outline btn-sm" data-pnr-view="${b.pnrNumber}">Details</button>
                                                ${canCancelBooking(b)
                                                    ? `<button type="button" class="btn btn-danger btn-sm" data-pnr-cancel="${b.pnrNumber}">${isWaitlisted(b) ? "Leave waitlist" : "Cancel"}</button>`
                                                    : ""
                                                }
                                            </div>
                                        </td>
                                    </tr>
                                `;
                            }).join("")}
                        </tbody>
                    </table>
                </div>
            `;

            container.querySelectorAll("[data-pnr-view]").forEach((btn) => {
                btn.addEventListener("click", () => {
                    const pnr = btn.getAttribute("data-pnr-view");
                    document.getElementById("pnrInput").value = pnr;
                    navigateTo("pnr");
                    lookupPnrStatus(pnr);
                });
            });

            container.querySelectorAll("[data-pnr-cancel]").forEach((btn) => {
                btn.addEventListener("click", () => {
                    const pnr = Number(btn.getAttribute("data-pnr-cancel"));
                    const booking = bookings.find((item) => item.pnrNumber === pnr);
                    if (booking) {
                        openCancelModal(booking);
                    }
                });
            });
        } catch (err) {
            if (err.name === "AbortError") return;
            container.innerHTML = `<div class="alert alert-error">${escapeHtml(err.message)}</div>`;
        }
    }

    // =======================================================
    // Shared Renderers & Utilities
    // =======================================================
    function isWaitlisted(booking) {
        return booking.bookingStatus === "WAITLISTED";
    }

    function canCancelBooking(booking) {
        return booking.bookingStatus === "CONFIRMED" || isWaitlisted(booking);
    }

    function renderBookingStatusBadge(booking) {
        if (isWaitlisted(booking)) {
            const position = booking.waitlistPosition ? ` · Position ${escapeHtml(booking.waitlistPosition)}` : "";
            return `<span class="badge badge-waitlisted">Waitlisted${position}</span>`;
        }
        return booking.bookingStatus === "CONFIRMED"
            ? `<span class="badge badge-confirmed">Confirmed</span>`
            : `<span class="badge badge-cancelled">${escapeHtml(booking.bookingStatus)}</span>`;
    }

    function renderBookingDetailBody(booking, journeyDate) {
        return `
            ${isWaitlisted(booking) ? `<p class="alert alert-info">Keep this PNR to check your status. The fare is recorded only when seats are confirmed for the whole group.</p>` : ""}
            <div class="details-grid" style="margin-bottom:20px;">
                <div class="detail-stat-box">
                    <span>Train</span>
                    <strong>#${booking.train.trainNumber} ${escapeHtml(booking.train.trainName)}</strong>
                </div>
                <div class="detail-stat-box">
                    <span>Route</span>
                    <strong>${escapeHtml(trainRouteLabel(booking.train))}</strong>
                </div>
                <div class="detail-stat-box">
                    <span>Passengers</span>
                    <strong>${booking.passengerCount}</strong>
                </div>
                <div class="detail-stat-box">
                    <span>${isWaitlisted(booking) ? "Fare recorded" : "Total fare"}</span>
                    <strong style="color:var(--blue-700);">${formatCurrency(booking.totalFare)}</strong>
                </div>
            </div>
            ${journeyDate ? `<p class="muted-text" style="margin-bottom:14px;">Selected Journey Date: <strong>${escapeHtml(journeyDate)}</strong></p>` : ""}

            <div class="table-wrapper">
                <table class="data-table">
                    <thead>
                        <tr>
                            <th>Passenger ID</th>
                            <th>Name</th>
                            <th>Age</th>
                            <th>Gender</th>
                            <th>Phone Number</th>
                        </tr>
                    </thead>
                    <tbody>
                        ${booking.passengers.map((p) => `
                            <tr>
                                <td><strong>#${p.passengerId}</strong></td>
                                <td>${escapeHtml(p.name)}</td>
                                <td>${p.age}</td>
                                <td>${escapeHtml(p.gender)}</td>
                                <td>${escapeHtml(p.phoneNumber)}</td>
                            </tr>
                        `).join("")}
                    </tbody>
                </table>
            </div>
        `;
    }

    function showToast(message, type = "info") {
        const container = document.getElementById("toastContainer");
        const toast = document.createElement("div");
        toast.className = `toast ${type}`;
        toast.textContent = message;
        container.appendChild(toast);
        setTimeout(() => {
            toast.remove();
        }, 4200);
    }

    function formatCurrency(amount) {
        const num = Number(amount);
        return Number.isFinite(num) ? `Rs. ${num.toFixed(2)}` : "Rs. 0.00";
    }

    function escapeHtml(value) {
        return String(value ?? "")
            .replace(/&/g, "&amp;")
            .replace(/</g, "&lt;")
            .replace(/>/g, "&gt;")
            .replace(/"/g, "&quot;")
            .replace(/'/g, "&#39;");
    }
})();
