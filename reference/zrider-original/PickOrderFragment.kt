package com.zomato.zorderflow.pickorder

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.CountDownTimer
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.library.zomato.uikit.data.RiderApiCallActionListener
import com.library.zomato.uikit.data.SubItemsProvider
import com.library.zomato.uikit.qrscan.ScanType
import com.library.zomato.uikit.qrscan.data.QrState
import com.library.zomato.uikit.qrscan.data.ScanQrData
import com.library.zomato.uikit.qrscan.ui.QrScanningFragment
import com.library.zomato.uikit.snippetUtils.models.RiderActionItemConstants
import com.library.zomato.uikit.snippets.orderv2.tasks.type1.TaskSnippetType1Data
import com.library.zomato.uikit.snippets.orderv2.tasks.type3.TaskSnippetType3Data
import com.library.zomato.uikit.snippets.orderv2.tasks.type4.TaskType4Data
import com.library.zomato.uikit.snippets.orderv2.tasks.type5.TaskType5Data
import com.library.zomato.uikit.snippets.orderv2.type11.OrderTextSnippetType11Data
import com.library.zomato.uikit.snippets.orderv2.type18.TitleLeftImageType18Data
import com.library.zomato.uikit.snippets.orderv2.type27.OrderTooltipType27Data
import com.library.zomato.uikit.snippets.orderv2.type4.TitleIconHeaderSnippetType4Data
import com.library.zomato.uikit.snippets.orderv2.type8.OrderImageSnippetType8Data
import com.library.zomato.uikit.snippets.orderv2.type9.OrderTimerType9Data
import com.library.zomato.uikit.snippets.orderv2.type9.OrderTimerType9VR
import com.library.zomato.uikit.snippets.type12.ButtonSnippetType12Data
import com.library.zomato.uikit.views.aerobar.aerobarType1.AerobarDataType1
import com.library.zomato.uikit.views.commonaerobar.CommonAerobarData
import com.library.zomato.uikit.views.gone
import com.library.zomato.uikit.views.slider.ZSlideToUnlock
import com.library.zomato.uikit.views.visible
import com.zomato.android.zcommons.utils.smoothScrollToPositionWithOffset
import com.zomato.commons.helpers.ResourceUtils
import com.zomato.commons.helpers.isNullOrEmpty
import com.zomato.driver.core.data.action.RiderAPICallActionResponse
import com.zomato.driver.core.utils.getSerializableData
import com.zomato.driver.network.utils.ResponseCodes
import com.zomato.driver.network.utils.handleResourceState
import com.zomato.notificationkit.notifications.payload.NotificationFeatures
import com.zomato.ui.atomiclib.data.action.ActionItemData
import com.zomato.ui.atomiclib.data.action.ApiCallActionData
import com.zomato.ui.atomiclib.data.interfaces.IdentifierInterface
import com.zomato.ui.atomiclib.utils.executeAfterAllRvAnimationsAreFinished
import com.zomato.ui.atomiclib.utils.rv.data.UniversalRvData
import com.zomato.ui.atomiclib.utils.rv.helper.SpanLayoutConfigGridLayoutManager
import com.zomato.zlocationkit.LocationKit
import com.zomato.zorderflow.BuildConfig
import com.zomato.zorderflow.IOrderFlowCommunicator
import com.zomato.zorderflow.OrderFlowModule
import com.zomato.zorderflow.SliderComponent
import com.zomato.zorderflow.ZOrderFlowViewModelFactory
import com.zomato.zorderflow.aerobar.AerobarComponent
import com.zomato.zorderflow.data.OrderFlowScreen
import com.zomato.zorderflow.databinding.FragmentPickOrderV2Binding
import com.zomato.zorderflow.initialaction.InitialActionData
import com.zomato.zorderflow.common.ZOrderRepoProvider
import com.zomato.zorderflow.navigation.NavPhaseStore
import com.zomato.zorderflow.notificaton.NotificationComponent
import com.zomato.zorderflow.pickorder.components.PickOrderInitialActionComponent
import com.zomato.zorderflow.pickorder.components.PickOrderNotificationComponent
import com.zomato.zorderflow.pickorder.components.PickOrderSliderComponent
import com.zomato.zorderflow.pickorder.components.PickOrderTaskComponent
import com.zomato.zorderflow.pickorder.curator.PickOrderCurator
import com.zomato.zorderflow.pickorder.data.PickOrderPageData
import com.zomato.zorderflow.pickorder.data.PickOrderTimer
import com.zomato.zorderflow.pickorder.interactions.PickOrderInteraction
import com.zomato.zorderflow.pickorder.viewmodel.PickOrderViewModel
import com.zomato.zorderflow.proactiveSupport.ProactiveSupportTrackingHelper
import com.zomato.zorderflow.tasks.Task
import com.zomato.zorderflow.tasks.TaskId
import com.zomato.zorderflow.tasks.TaskState
import com.zomato.zorderflow.toolbar.ToolbarComponent
import com.zomato.zorderflow.utils.OrderflowUtils
import com.zomato.zorderflow.views.ZOrderBaseFragment
import com.zomato.zorderflow.walkpickup.WalkToPickupFragment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class PickOrderFragment : ZOrderBaseFragment<FragmentPickOrderV2Binding, PickOrderViewModel>(),
    ZOrderBaseFragment.AerobarInteractionHandler,
    ZSlideToUnlock.ZSlideToUnlockInteraction {

    private var timer: CountDownTimer? = null

    override val loadingView get() = viewBinding.loadingView

    private val pickOrderCurator by lazy { PickOrderCurator(requireContext(), taskComponent) }

    private val locatePickupTooltip by lazy {
        LocatePickupTooltipController(
            context = requireContext(),
            scope = lifecycleScope,
            pageName = getPageName(),
            isScreenVisible = ::isPickOrderUncovered,
            onShow = { tooltip ->
                locatePickupOverlay = LocatePickupTooltipOverlay(
                    overlay = viewBinding.tooltipOverlay,
                    list = viewBinding.recyclerView,
                    onClick = ::onLocatePickupTooltipClicked,
                ).also { it.show(tooltip) }
                tracker.trackLocatePickupCoachmarkShown(OrderflowUtils.getOrderIdsList(getOrderIds()).firstOrNull())
            },
            onDismiss = {
                locatePickupOverlay?.hide()
                pickOrderCurator.dismissLocatePickupTooltip()
            },
        )
    }

    private var locatePickupOverlay: LocatePickupTooltipOverlay? = null

    private fun isPickOrderUncovered() = isAdded && parentFragmentManager.fragments.none { it is WalkToPickupFragment }

    private val backStackListener = FragmentManager.OnBackStackChangedListener {
        if (isPickOrderUncovered()) locatePickupTooltip.onPageData(pickOrderCurator.locatePickupTooltip)
    }

    override fun onMapClicked() {
        if (!locatePickupTooltip.hasShown) return
        locatePickupTooltip.stop()
        locatePickupOverlay?.hide()
        pickOrderCurator.dismissLocatePickupTooltip()
    }

    private fun onLocatePickupTooltipClicked() {
        val clickAction = pickOrderCurator.locatePickupTooltip?.clickAction
        tracker.trackLocatePickupCoachmarkClicked(OrderflowUtils.getOrderIdsList(getOrderIds()).firstOrNull())
        locatePickupTooltip.stop()
        locatePickupOverlay?.hide()
        pickOrderCurator.dismissLocatePickupTooltip()
        handleOrderFlowClickActions(clickAction)
    }

    private val taskComponent get() = componentManager.getCurrentScreenTaskComponent() as? PickOrderTaskComponent

    private val sliderComponent get() = componentManager.getCurrentSliderComponent() as? PickOrderSliderComponent

    private val initialActionComponent
        get() = componentManager.getCurrentScreenInitialActionComponent() as? PickOrderInitialActionComponent

    private val toolbarComponent get() = componentManager.getCurrentScreenToolbarComponent()

    private val aerobars get() = (viewModel?.pageResponse?.pageData?.data as? PickOrderPageData)?.aerobars

    private val taskResultLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode != Activity.RESULT_OK) return@registerForActivityResult
            handleTaskResult(it.data)
        }

    private val initialActionResultLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode != Activity.RESULT_OK) return@registerForActivityResult
            handleInitialActionResult(it.data)
        }

    private val resultLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode != Activity.RESULT_OK) return@registerForActivityResult
            handleResult(it.data)
        }

    private val proactiveSupportTrackingHelper by lazy {
        ProactiveSupportTrackingHelper(OrderFlowScreen.PICK_ORDER.value)
    }

    override fun getPageName() = OrderFlowScreen.PICK_ORDER.value

    override fun getAerobarView() = viewBinding.aerobarContainer

    override fun getOrderSliderView() = viewBinding.slideToUnlock

    override fun getTaskResultLauncher() = taskResultLauncher

    override fun getInitialActionResultLauncher() = initialActionResultLauncher

    override fun getResultLauncher() = resultLauncher

    override fun getOrderCurator() = pickOrderCurator

    override fun getTaskList() =
        (viewModel?.pageResponse?.pageData?.data as? PickOrderPageData)?.tasks ?: arrayListOf()

    override fun getComponentLists(communicator: IOrderFlowCommunicator) = listOf(
        PickOrderTaskComponent(communicator),
        ToolbarComponent(communicator),
        AerobarComponent(communicator),
        PickOrderInitialActionComponent(communicator),
        PickOrderSliderComponent(communicator),
        PickOrderNotificationComponent(communicator)
    )

    override fun getOrderPageViewModel(): PickOrderViewModel {
        return ViewModelProvider(this, ZOrderFlowViewModelFactory())[PickOrderViewModel::class.java]
    }

    override fun getBaseVRList(): ArrayList<Any>? = pickOrderCurator.getVrList(pickOrderInteraction)

    override fun onTaskStateChanged() = handleSliderState()

    override fun refreshPageDataApi(source: String) = getPageData(source)

    override fun initRecyclerView() {
        viewBinding.recyclerView.apply {
            itemAnimator = null
            adapter = super.adapter
            layoutManager = SpanLayoutConfigGridLayoutManager(
                context = context,
                interaction = object : SpanLayoutConfigGridLayoutManager.DataProvider {
                    override fun getItemAtPosition(position: Int) =
                        this@PickOrderFragment.adapter?.getItem(position)
                }
            )
            val decorationCount = itemDecorationCount
            repeat(decorationCount) {
                runCatching { removeItemDecorationAt(it) }
            }
            curator?.getRvDecorations(super.adapter)?.forEach { addItemDecoration(it) }
        }
    }

    override fun initViews() {
        if (!BuildConfig.DEBUG) {
            requireActivity().window?.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE
            )
        }
        setAerobarHandler(this)
        parentFragmentManager.addOnBackStackChangedListener(backStackListener)
        viewBinding.noContentView.setOnRefreshClickListener { getPageData("pick_order_ncv_click") }
        toolbarComponent?.toolbarInteraction?.let { viewBinding.toolbar.setInteraction(it) }
        getPageData("pick_order_init_views")
    }

    override fun setObservers() {
        viewModel?.pageResponseLiveData?.observe(viewLifecycleOwner) {
            handleResourceState(
                resource = it,
                success = { response ->
                    tracker.trackPageDataSuccess(
                        (response.pageData?.data as? PickOrderPageData)
                            ?.tasks?.map { task -> task.taskId }?.toList()
                    )
                    handleSuccessState()
                },
                loading = { handleLoadingState() },
                error = { message ->
                    tracker.trackPageDataFailure(message)
                    handleErrorState(message)
                }
            )
        }

        viewModel?.validateOrderTransfer?.observe(viewLifecycleOwner) {
            handleResourceState(
                resource = it,
                loading = { },
                success = {
                    taskComponent?.showOrderTransferSuccessDialog()
                    getPageData("pick_order_validate_order_transfer_success")
                },
                error = { message -> ResourceUtils.showShortToast(message) }
            )
        }
    }

    private fun getPageData(source: String) {
        releaseTimer()
        tracker.trackPageApiTriggered(getOrderPageBody(), source)
        viewModel?.getPageData(
            pageName = getPageName(),
            body = getOrderPageBody(),
            onInitTimer = { setupTimer((it.pageData?.data as? PickOrderPageData)?.pickOrderTimer) }
        )
    }

    override fun handleLoadingState(data: UniversalRvData?) {
        if (!adapter?.getItems().isNullOrEmpty()) return
        viewBinding.apply {
            loadingView.showLoading()
            noContentView.gone()
            contentGroup.gone()
        }
    }

    override fun handleSuccessState() {
        super.handleSuccessState()
        val pageData = viewModel?.pageResponse?.pageData?.data as? PickOrderPageData
        viewBinding.apply {
            loadingView.hideLoading()
            noContentView.gone()
            contentGroup.visible()
            toolbar.setData(toolbarComponent?.getToolbarData(viewModel?.pageResponse?.toolbarData))
        }
        setupSlider()
        setupAerobars()
        handleChatObservers(pageData)
        handleInitialActions(pageData?.initialActions)
        curator?.curatePageData(viewModel?.pageResponse)?.let { list -> adapter?.setItems(list) }
        locatePickupTooltip.onPageData(pickOrderCurator.locatePickupTooltip)
    }

    private fun handleChatObservers(pageData: PickOrderPageData?) {
        if (pageData?.isChatEnabled == true) {
            setupChatNotificationObserver(getPageName())
            handleChatPolling()
        }
    }

    private fun setupAerobars() {
        handleAerobarDataChangeListener(aerobars ?: arrayListOf())
        viewModel?.pageResponse?.bottomAerobar?.let {
            viewBinding.bottomAerobar.visible()
            viewBinding.bottomAerobar.setData(it)
            viewBinding.bottomAerobar.setInteraction(pickOrderInteraction)
        } ?: run {
            viewBinding.bottomAerobar.gone()
        }
    }

    private fun setupSlider() {
        viewBinding.slideToUnlock.setData(viewModel?.pageResponse?.sliderData)
        viewBinding.slideToUnlock.setOnUnlockListener(this@PickOrderFragment)
        handleSliderState()
    }

    private fun handleSliderState() {
        if (taskComponent?.taskPending == true) viewBinding.slideToUnlock.disableSlider()
        else viewBinding.slideToUnlock.enableSlider()
        tracker.sliderStateToggled(taskComponent?.taskPending == true)
    }

    private fun setupTimer(pickTimer: PickOrderTimer?) {
        val duration = pickTimer?.timer?.duration
        if (duration == null) {
            releaseTimer()
            return
        }
        if (timer != null) return
        timer = object : CountDownTimer(duration, MILLISECONDS) {
            override fun onFinish() {
                getPageData("pick_order_timer_finish")
            }

            override fun onTick(millisUntilFinished: Long) {
                updateTimer(pickOrderCurator.getTimerInfo(pickTimer), millisUntilFinished)
            }
        }.start()
    }

    override fun handleErrorState(message: String?) {
        viewBinding.apply {
            contentGroup.gone()
            loadingView.hideLoading()
            OrderFlowModule.communicator.handleNCVPageDataError(noContentView)
        }
    }

    override fun inflate(
        layoutInflator: LayoutInflater,
        container: ViewGroup?,
        attachToRoot: Boolean
    ) = FragmentPickOrderV2Binding.inflate(layoutInflator, container, false)

    private val pickOrderInteraction = object : PickOrderInteraction {

        override fun onOrderTooltipType27Clicked(data: OrderTooltipType27Data?) {
            handleOrderFlowClickActions(data?.clickAction)
        }

        override fun onType15ItemClick(data: ActionItemData?) {
            handleOrderFlowClickActions(data)
        }

        override fun onType15RightTitleClick(data: ActionItemData?) {
            handleOrderFlowClickActions(data)
        }

        override fun onHeaderSnippetType4Click(data: TitleIconHeaderSnippetType4Data?) {
            if (data?.clickAction != null) handleOrderFlowClickActions(data.clickAction)
            else toggleDropDown(data)
        }

        override fun onCommonAerobarImpression(data: CommonAerobarData?): Boolean {
            proactiveSupportTrackingHelper.trackNudgeViewed(data?.id)
            return true
        }

        override fun onCommonAerobarRightLabelInteraction(data: CommonAerobarData?) {
            proactiveSupportTrackingHelper.trackNudgeClicked(data?.id)
            handleOrderFlowClickActions(data?.rightButtonData?.clickAction)
        }

        override fun onButtonClicked(
            clickAction: ActionItemData?, id: String?,
            secondaryClickAction: ActionItemData?,
            metaData: HashMap<String?, String?>?
        ) {
            tracker.trackPageButtonClick(clickAction, id)
            handleOrderFlowClickActions(clickAction)
        }

        override fun onTimerType9SubtitleClicked(data: OrderTimerType9Data?) {
            handleOrderFlowClickActions(data?.actionItemData)
        }

        override fun onTaskSnippetType1ButtonClicked(data: TaskSnippetType1Data?) {
            taskComponent?.resolveActionItemData(data?.primaryButton?.clickAction)
        }

        override fun onTaskSnippetType1SecondaryButtonClicked(data: TaskSnippetType1Data?) {
            taskComponent?.resolveActionItemData(data?.secondaryButton?.clickAction)
        }

        override fun onAerobarType1Click(aerobarDataType1: AerobarDataType1?) {
            handleOrderFlowClickActions(aerobarDataType1?.clickAction)
        }

        override fun onType18SnippetClick(data: ActionItemData?) {
            handleOrderFlowClickActions(data)
        }

        override fun onTopRightIconClicked(data: OrderImageSnippetType8Data?) {
            handleOrderFlowClickActions(data?.topLeftIcon?.clickAction)
        }

        override fun onType11TitleClicked(data: OrderTextSnippetType11Data?) {
            handleOrderFlowClickActions(data?.actionData)
        }

        override fun onType3CheckBoxClicked(data: TaskSnippetType3Data?) {
            taskComponent?.updateTaskLocally(
                taskId = data?.id,
                state = if (data?.checkBoxData?.isChecked == false) TaskState.SUCCESS else TaskState.DEFAULT
            )
        }

        override fun onType8SnippetClick(data: OrderImageSnippetType8Data?) {
            handleOrderFlowClickActions(data?.actionItemData)
        }

        override fun onTaskType4Click(data: TaskType4Data?) {
            if (data?.actionItemData != null) taskComponent?.resolveActionItemData(data.actionItemData)
            else toggleDropDown(data)
        }

        override fun onTaskType4RightButtonClick(data: TaskType4Data?) {
            taskComponent?.resolveActionItemData(data?.rightButton?.clickAction)
        }

        override fun onTaskType5RightButtonClick(data: TaskType5Data?) {
            taskComponent?.resolveActionItemData(data?.rightButton?.clickAction)
        }

        override fun onTopContainerRightTitleClicked(data: TaskType5Data?) {
            handleOrderFlowClickActions(data?.topContainer?.actionData)
        }

        override fun getFragmentManager() = childFragmentManager

        override fun getZLifecycleObserver() = zLifecycleObserver

        override fun onType18RightTitleClicked(data: ActionItemData?)  {
            handleOrderFlowClickActions(data)
        }

        override fun onType8ButtonClick(data: OrderImageSnippetType8Data?) {
            handleGenericPageAction(data?.id, data?.button?.clickAction)
        }

        override fun onType18ButtonClick(data: TitleLeftImageType18Data?) {
            handleGenericPageAction(data?.id, data?.button?.clickAction)
        }

        override fun onButtonType12Clicked(data: ButtonSnippetType12Data?) {
            handleGenericPageAction(data?.id, data?.buttonData?.clickAction)
        }

        override fun getZLifecycleObserverForV2Type105Snippet() = zLifecycleObserver

        override fun getScreenNameForV2Type105Snippet() = getPageName()

        override fun getScreenNameForV2Type109AudioSnippet() =  getPageName()

    }

    // snippet interactions for both task & page snippets
    private fun handleGenericPageAction(id: String?, data: ActionItemData?) {
        when (id) {
            TaskId.STORE_ITEMS_HANDSHAKE.name,
            TaskId.BUDDY_RIDER_HANDSHAKE.name -> taskComponent?.resolveActionItemData(data)
            else -> handleOrderFlowClickActions(data)
        }
    }

    private fun updateTimer(data: OrderTimerType9Data?, millisUntilFinished: Long) {
        data ?: return
        val timerSnippet = adapter?.getItems()?.find {
            it is OrderTimerType9Data && (it as? IdentifierInterface)?.id == data.id
        } as? OrderTimerType9Data ?: return
        val index = adapter?.getItems()?.indexOf(timerSnippet)
        if (index == null || index == RecyclerView.NO_POSITION) return
        timerSnippet.timer = timerSnippet.timer?.updateTimerInfo(millisUntilFinished.div(MILLISECONDS))
        adapter?.notifyItemChanged(index, OrderTimerType9VR.Type9UpdateState.TimerUpdate(timerSnippet))
    }

    private fun toggleDropDown(data: SubItemsProvider?) {
        val items = adapter?.getItems()
        if (data?.isExpandable == false || items == null) return

        val header = items.find { (it as? SubItemsProvider)?.id == data?.id } ?: return
        val position = items.indexOf(header)

        if (position == RecyclerView.NO_POSITION ||
            header !is SubItemsProvider ||
            header.subItems.isNullOrEmpty()
        ) return

        if (header.isExpanded) {
            adapter?.removeItems(position.inc(), header.subItems?.size ?: 0)
            header.rightIcon = pickOrderCurator.iconExpand
            adapter?.updateItem(header)
        } else {
            adapter?.addItems(header.subItems.orEmpty(), position.inc())
            header.rightIcon = pickOrderCurator.iconCollapse
            adapter?.updateItem(header)
            viewBinding.recyclerView.executeAfterAllRvAnimationsAreFinished {
                viewBinding.recyclerView.smoothScrollToPositionWithOffset(position, 300)
            }
        }
        header.isExpanded = header.isExpanded.not()

        if (header.isExpanded && header.id == DROP_DETAILS_HEADER_ID) {
            viewModel?.addCustomerDetailsViewedOrderId()
        }

        tracker.trackSubItemsExpandCollapse(headerId = header.id, isExpanded = header.isExpanded)
    }

    private fun handleInitialActionResult(result: Intent?) {
        result ?: return
        CoroutineScope(Dispatchers.IO + defaultHandler).launch {
            initialActionComponent?.uploadImage(result)
        }
    }

    private fun handleResult(result: Intent?) {
        result ?: return
        val resultAction = result.getSerializableData<ActionItemData>(QrScanningFragment.RESULT_ACTION)
        if (resultAction != null) {
            handleOrderFlowClickActions(resultAction)
            return
        }
    }

    private fun handleTaskResult(result: Intent?) {
        result ?: return
        val resultTaskId = result.getStringExtra(Task.TASK_ID)
        val barcode = result.getStringExtra(DETECTED_BARCODE)
        val qrScanResult = result.getSerializableData<ScanQrData>(RiderActionItemConstants.SCAN_QR)
        val clickAction = result.getSerializableData<ActionItemData>(QrScanningFragment.BOTTOM_CTA_CLICK_ACTION)
        val resultAction = result.getSerializableData<ActionItemData>(QrScanningFragment.RESULT_ACTION)
        when {
            resultAction != null -> taskComponent?.resolveActionItemData(resultAction)
            qrScanResult != null -> handleQrScanResult(qrScanResult)
            !barcode.isNullOrEmpty() -> taskComponent?.onBarcodeResult(barcode)
            resultTaskId == TaskId.VALIDATE_TRANSFER_ORDER.name -> taskComponent?.onTransferOtpVerified()
            clickAction != null -> taskComponent?.resolveActionItemData(clickAction)
            else -> CoroutineScope(Dispatchers.IO + defaultHandler).launch { taskComponent?.uploadImage(result) }
        }
    }

    private fun handleQrScanResult(qrScanResult: ScanQrData) {
        when (qrScanResult.type) {
            ScanType.STORE_ITEMS_HANDSHAKE.name,
            ScanType.PICKUP_HANDSHAKE.name, ScanType.ITEM_HANDSHAKE.name, ScanType.PICKER_SCAN.name -> {
                if (qrScanResult.qrList?.any { it.state == QrState.COMPLETE.state } == true) {
                    qrScanningViewModel.acknowledgeQrScan(qrScanResult)
                }
            }
            ScanType.BUDDY_HANDSHAKE.name -> refreshPageDataApi("buddy_handshake_qr_result")
            ScanType.ORDER_BILL_SCAN.name -> refreshPageDataApi("pick_order_handle_qr_result")
        }
    }

    private fun handleInitialActions(initialActions: List<InitialActionData>?) {
        if (initialActions.isNullOrEmpty()) return
        viewBinding.recyclerView.executeAfterAllRvAnimationsAreFinished {
            initialActionComponent?.handleInitialActions(
                initialActions = initialActions,
                zLifecycleObserver = zLifecycleObserver,
                orderIds = getOrderIds()
            )
        }
    }

    override fun onUnlock() {
        context?.let {
            viewLifecycleOwner.lifecycleScope.launch {
                OrderFlowModule.communicator.getBatteryApiData()?.apply {
                    viewModel?.updateBatteryInfo(batteryData = this)
                }
            }
        }
        tracker.trackSwipePickOrder(viewModel?.pageResponse?.sliderData?.clickAction)

        sliderComponent?.handleSlideAction(
            actionItemData = viewModel?.pageResponse?.sliderData?.clickAction,
            apiCallActionListener = object : RiderApiCallActionListener {

                override fun onStarted(apiCallActionData: ApiCallActionData?) { }

                override fun onSuccess(apiCallActionData: ApiCallActionData?, response: RiderAPICallActionResponse?) {
                    viewBinding.slideToUnlock.resetSlider()
                    tracker.sliderReset()
                    if (apiCallActionData?.id == SliderComponent.MARK_PICKUP &&
                        response?.status?.code == ResponseCodes.SUCCESS) {
                        OrderflowUtils.getOrderIdsList(getOrderIds()).forEach(::switchBackToBike)
                        val externalOrderIds = OrderFlowModule.communicator.getExternalOrderIdsFromInternal(
                            OrderflowUtils.getOrderIdsList(getOrderIds()))
                        OrderFlowModule.communicator.runSanityChecks("swipe_pick_order")
                        OrderFlowModule.communicator.handleOrderStateEvent(
                            OrderFlowScreen.PICK_ORDER.name,
                            orderIds = externalOrderIds)
                    }
                }

                override fun onFailure(apiCallActionData: ApiCallActionData?) {
                    viewBinding.slideToUnlock.resetSlider()
                    tracker.sliderReset()
                }

            }
        )
    }

    private fun switchBackToBike(orderId: String) {
        val wasWalkingInMemory = NavPhaseStore.clear(orderId)
        val rider = LocationKit.getLatestZLocation()
        CoroutineScope(Dispatchers.IO + defaultHandler).launch {
            val wasWalking = wasWalkingInMemory || ZOrderRepoProvider.getTripRepo().isPickupWalkStarted(orderId)
            if (!wasWalking) return@launch
            tracker.trackWalkToBikeSwitch(orderId, rider.latitude, rider.longitude, "order_picked")
        }
    }

    private fun releaseTimer() {
        timer?.cancel()
        timer = null
    }

    override fun onDestroyView() {
        super.onDestroyView()
        activity?.window?.clearFlags(
            WindowManager.LayoutParams.FLAG_SECURE
        )
        releaseTimer()
        parentFragmentManager.removeOnBackStackChangedListener(backStackListener)
        locatePickupTooltip.stop()
        locatePickupOverlay?.hide()
        locatePickupOverlay = null
        if (locatePickupTooltip.hasShown) pickOrderCurator.dismissLocatePickupTooltip()
    }

    override fun triggerNotifications(){
        lifecycleScope.launch {
            OrderFlowModule.communicator.deleteNotificationByFeature(
                NotificationFeatures.CUSTOMER_ADDRESS_CHANGE.value)
            OrderFlowModule.communicator.triggerNotifications(
                context, NotificationComponent.REACHED_SHOP_TRIGGER)
        }
    }

    companion object {

        private const val DROP_DETAILS_HEADER_ID = "drop_details_header"
        private const val DETECTED_BARCODE = "detected_barcode"
        private const val MILLISECONDS = 60000L

        fun newInstance(params: Bundle? = null) = PickOrderFragment().apply {
            arguments = params
        }
    }

}
