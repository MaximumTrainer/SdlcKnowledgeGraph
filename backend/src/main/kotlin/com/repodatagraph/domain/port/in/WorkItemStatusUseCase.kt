package com.repodatagraph.domain.port.`in`

import com.repodatagraph.domain.model.WorkItemStatus

/** A work item's state in each environment (#89, FR5), for a consumer reconciling the events it missed. */
interface WorkItemStatusUseCase {
    /** The status of the work item with this URI; refuses a missing uri and a work item the graph does not hold. */
    fun statusOf(uri: String?): WorkItemStatus
}
